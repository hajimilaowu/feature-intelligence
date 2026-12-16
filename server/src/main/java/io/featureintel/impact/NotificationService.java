package io.featureintel.impact;

import io.featureintel.progress.RequirementChange;
import io.featureintel.progress.RequirementService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.ForbiddenException;
import io.featureintel.shared.Json;
import io.featureintel.shared.NotFoundException;
import io.featureintel.shared.Sql;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.util.*;

/**
 * Notifications about integration changes and their life cycle:
 * 待处理 (PENDING) → 处理中 (IN_PROGRESS) → 已解决 (RESOLVED) or 已忽略 (IGNORED, a reason is required).
 * Closed notifications can be reopened. Every move is kept as history.
 */
@Service
public class NotificationService {

    public static final int MAX_NOTE_LENGTH = 2000;

    record Snapshot(long id, long recipientPersonId, NotificationStatus status, String note, long version) {
    }

    private final JdbcClient jdbc;
    private final ChangeQueries changes;
    private final ApplicationEventPublisher events;
    private final RequirementService requirements;

    NotificationService(JdbcClient jdbc, ChangeQueries changes, ApplicationEventPublisher events,
                        RequirementService requirements) {
        this.requirements = requirements;
        this.jdbc = jdbc;
        this.changes = changes;
        this.events = events;
    }

    void create(long projectId, long eventId, long recipient, List<ImpactReason> reasons) {
        Optional<Long> id = jdbc.sql("""
                        insert into notification(project_id, impact_event_id, recipient_person_id, reasons)
                        values (?, ?, ?, cast(? as jsonb)) on conflict (impact_event_id, recipient_person_id) do nothing returning id""")
                .params(projectId, eventId, recipient, Json.write(reasons))
                .query(Long.class).optional();
        id.ifPresent(n -> {
            history(n, null, NotificationStatus.PENDING, null, "SYSTEM", null);
            events.publishEvent(new NotificationCreated(n, projectId, recipient));
        });
    }

    /** A requirement change of a feature this person depends on or owns. */
    void createForRequirement(long projectId, long requirementChangeId, long recipient, List<ImpactReason> reasons) {
        Optional<Long> id = jdbc.sql("""
                        insert into notification(project_id, requirement_change_id, recipient_person_id, reasons)
                        values (?, ?, ?, cast(? as jsonb))
                        on conflict (requirement_change_id, recipient_person_id) where requirement_change_id is not null
                        do nothing returning id""")
                .params(projectId, requirementChangeId, recipient, Json.write(reasons))
                .query(Long.class).optional();
        id.ifPresent(n -> {
            history(n, null, NotificationStatus.PENDING, null, "SYSTEM", null);
            events.publishEvent(new NotificationCreated(n, projectId, recipient));
        });
    }

    public int countForRequirement(long requirementChangeId) {
        return jdbc.sql("select count(*) from notification where requirement_change_id = ?").param(requirementChangeId)
                .query(Integer.class).single();
    }

    /** A person's notifications that still need them (pending or in progress), pending first, newest first. */
    public List<Views.NotificationView> open(long projectId, long recipient, int limit) {
        return views(jdbc.sql("""
                        select n.id, n.status, n.note, n.reasons, n.impact_event_id, n.requirement_change_id, n.created_at, n.updated_at, n.version,
                               p.id as person_id, p.display_name, p.primary_email
                        from notification n join person p on p.id = n.recipient_person_id
                        where n.project_id = :project and n.recipient_person_id = :recipient
                          and n.status in ('PENDING', 'IN_PROGRESS')
                        order by case n.status when 'PENDING' then 0 else 1 end, n.created_at desc, n.id desc
                        limit :limit""")
                .param("project", projectId).param("recipient", recipient).param("limit", Math.max(1, Math.min(limit, 100)))
                .query(this::rowMap).list());
    }

    /** How many notifications still need a person, so a short summary can say "and N more". */
    public int countOpen(long projectId, long recipient) {
        return jdbc.sql("""
                        select count(*) from notification
                        where project_id = ? and recipient_person_id = ? and status in ('PENDING', 'IN_PROGRESS')""")
                .params(projectId, recipient).query(Integer.class).single();
    }

    List<Snapshot> ofEvent(long eventId) {
        return jdbc.sql("select id, recipient_person_id, status, note, version from notification where impact_event_id = ? order by id")
                .param(eventId)
                .query((rs, i) -> new Snapshot(rs.getLong("id"), rs.getLong("recipient_person_id"),
                        NotificationStatus.valueOf(rs.getString("status")), rs.getString("note"), rs.getLong("version")))
                .list();
    }

    void closeBySystem(long id, String note) {
        Snapshot s = snapshot(id);
        move(s, NotificationStatus.RESOLVED, note, "SYSTEM", null);
    }

    public List<Views.NotificationView> list(long projectId, Long recipient, NotificationStatus status, int limit) {
        StringBuilder sql = new StringBuilder("""
                select n.id, n.status, n.note, n.reasons, n.impact_event_id, n.requirement_change_id, n.created_at, n.updated_at, n.version,
                       p.id as person_id, p.display_name, p.primary_email
                from notification n join person p on p.id = n.recipient_person_id where n.project_id = :project""");
        Map<String, Object> params = new HashMap<>();
        params.put("project", projectId);
        if (recipient != null) {
            sql.append(" and n.recipient_person_id = :recipient");
            params.put("recipient", recipient);
        }
        if (status != null) {
            sql.append(" and n.status = :status");
            params.put("status", status.name());
        }
        sql.append(" order by n.created_at desc, n.id desc limit :limit");
        params.put("limit", Math.max(1, Math.min(limit, 500)));
        return views(jdbc.sql(sql.toString()).params(params).query(this::rowMap).list());
    }

    public Views.NotificationView get(long id) {
        List<Map<String, Object>> rows = jdbc.sql("""
                        select n.id, n.status, n.note, n.reasons, n.impact_event_id, n.requirement_change_id, n.created_at, n.updated_at, n.version,
                               p.id as person_id, p.display_name, p.primary_email
                        from notification n join person p on p.id = n.recipient_person_id where n.id = ?""")
                .param(id).query(this::rowMap).list();
        if (rows.isEmpty()) {
            throw new NotFoundException("Notification " + id + " not found");
        }
        return views(rows).getFirst();
    }

    /** A person moves a notification. Ignoring needs a reason so others can see why it was safe to ignore. */
    @Transactional
    public Views.NotificationView transition(long id, NotificationStatus target, String note, Long actorPersonId,
                                             Long expectedVersion) {
        return transition(id, target, note, actorPersonId, expectedVersion, "USER");
    }

    /**
     * The recipient moves their own notification from inside an AI coding tool, after asking the developer. Kept in
     * the history as actor {@code AI}, so everyone can tell it apart from a click on the web page. A resolution needs
     * a note too: it is what the next person reading the history wants to know.
     */
    @Transactional
    public Views.NotificationView transitionFromAgent(long id, NotificationStatus target, String note, long recipientPersonId) {
        Snapshot s = snapshot(id);
        if (s.recipientPersonId() != recipientPersonId) {
            throw new ForbiddenException("只能处理发给自己的通知");
        }
        if (target == NotificationStatus.RESOLVED && (note == null || note.isBlank())) {
            throw new BadRequestException("标记已解决时请写一句是怎么处理的");
        }
        return transition(id, target, note, recipientPersonId, null, "AI");
    }

    private Views.NotificationView transition(long id, NotificationStatus target, String note, Long actorPersonId,
                                              Long expectedVersion, String actor) {
        if (target == null) {
            throw new BadRequestException("status is required");
        }
        String trimmed = note == null ? null : note.strip();
        if (trimmed != null && trimmed.isEmpty()) {
            trimmed = null;
        }
        if (trimmed != null && trimmed.length() > MAX_NOTE_LENGTH) {
            throw new BadRequestException("note is longer than " + MAX_NOTE_LENGTH + " characters");
        }
        if (target == NotificationStatus.IGNORED && trimmed == null) {
            throw new BadRequestException("忽略通知需要填写原因");
        }
        Snapshot s = snapshot(id);
        if (expectedVersion != null && expectedVersion != s.version()) {
            throw new OptimisticLockingFailureException("Notification " + id + " was changed by someone else");
        }
        if (actorPersonId != null && jdbc.sql("select count(*) from person p join notification n on n.project_id = p.project_id where n.id = ? and p.id = ?")
                .params(id, actorPersonId).query(Integer.class).single() == 0) {
            throw new BadRequestException("Unknown person " + actorPersonId);
        }
        if (!s.status().canMoveTo(target)) {
            throw new BadRequestException("Cannot move a notification from " + s.status() + " to " + target);
        }
        move(s, target, trimmed, actor, actorPersonId);
        return get(id);
    }

    public List<Views.Transition> history(long id) {
        snapshot(id);
        return jdbc.sql("""
                        select t.from_status, t.to_status, t.actor, t.note, t.at, p.id as person_id, p.display_name, p.primary_email
                        from notification_transition t left join person p on p.id = t.actor_person_id
                        where t.notification_id = ? order by t.at, t.id""")
                .param(id)
                .query((rs, i) -> new Views.Transition(
                        rs.getString("from_status") == null ? null : NotificationStatus.valueOf(rs.getString("from_status")),
                        NotificationStatus.valueOf(rs.getString("to_status")), rs.getString("actor"),
                        Sql.nullableLong(rs, "person_id") == null ? null
                                : new Views.PersonRef(rs.getLong("person_id"), rs.getString("display_name"), rs.getString("primary_email")),
                        rs.getString("note"), Sql.instant(rs, "at")))
                .list();
    }

    long projectOf(long id) {
        return jdbc.sql("select project_id from notification where id = ?").param(id).query(Long.class).optional()
                .orElseThrow(() -> new NotFoundException("Notification " + id + " not found"));
    }

    private void move(Snapshot s, NotificationStatus target, String note, String actor, Long actorPersonId) {
        int updated = jdbc.sql("""
                        update notification set status = ?, note = ?, updated_at = now(), version = version + 1
                        where id = ? and version = ?""")
                .params(target.name(), note, s.id(), s.version())
                .update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Notification " + s.id() + " was changed by someone else");
        }
        history(s.id(), s.status(), target, actorPersonId, actor, note);
    }

    private void history(long id, NotificationStatus from, NotificationStatus to, Long actorPersonId, String actor, String note) {
        jdbc.sql("insert into notification_transition(notification_id, from_status, to_status, actor_person_id, actor, note) values (?, ?, ?, ?, ?, ?)")
                .params(id, from == null ? null : from.name(), to.name(), actorPersonId, actor, note)
                .update();
    }

    private Snapshot snapshot(long id) {
        return jdbc.sql("select id, recipient_person_id, status, note, version from notification where id = ?")
                .param(id)
                .query((rs, i) -> new Snapshot(rs.getLong("id"), rs.getLong("recipient_person_id"),
                        NotificationStatus.valueOf(rs.getString("status")), rs.getString("note"), rs.getLong("version")))
                .optional().orElseThrow(() -> new NotFoundException("Notification " + id + " not found"));
    }

    private Map<String, Object> rowMap(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        Map<String, Object> m = new HashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("status", rs.getString("status"));
        m.put("note", rs.getString("note"));
        m.put("reasons", rs.getString("reasons"));
        m.put("event", Sql.nullableLong(rs, "impact_event_id"));
        m.put("requirement", Sql.nullableLong(rs, "requirement_change_id"));
        m.put("created", Sql.instant(rs, "created_at"));
        m.put("updated", Sql.instant(rs, "updated_at"));
        m.put("version", rs.getLong("version"));
        m.put("person", new Views.PersonRef(rs.getLong("person_id"), rs.getString("display_name"), rs.getString("primary_email")));
        return m;
    }

    private List<Views.NotificationView> views(List<Map<String, Object>> rows) {
        Map<Long, Views.ChangeView> byEvent = changes.byEventIds(rows.stream().map(r -> (Long) r.get("event"))
                .filter(Objects::nonNull).toList());
        Map<Long, RequirementChange> byRequirement = requirements.byIds(rows.stream().map(r -> (Long) r.get("requirement"))
                .filter(Objects::nonNull).distinct().toList()).stream()
                .collect(java.util.stream.Collectors.toMap(RequirementChange::id, c -> c));
        return rows.stream().map(r -> new Views.NotificationView((Long) r.get("id"),
                NotificationStatus.valueOf((String) r.get("status")), (String) r.get("note"), (Views.PersonRef) r.get("person"),
                Json.read((String) r.get("reasons"), new TypeReference<List<ImpactReason>>() {
                }), r.get("event") == null ? null : byEvent.get((Long) r.get("event")),
                r.get("requirement") == null ? null : byRequirement.get((Long) r.get("requirement")),
                (java.time.Instant) r.get("created"), (java.time.Instant) r.get("updated"), (Long) r.get("version"))).toList();
    }
}
