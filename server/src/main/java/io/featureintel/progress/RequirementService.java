package io.featureintel.progress;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureService;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.ForbiddenException;
import io.featureintel.shared.NotFoundException;
import io.featureintel.shared.Sql;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * Requirement changes of a feature. Recording one tells the people whose features depend on it (see the impact
 * module), and, when it names a new requirement version, moves the feature's version too.
 */
@Service
public class RequirementService {

    public record NewChange(String summary, String reason, String requestedBy, String requirementVersion) {
    }

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final FeatureService features;
    private final ApplicationEventPublisher events;

    RequirementService(JdbcClient jdbc, ProjectService projects, FeatureService features, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.features = features;
        this.events = events;
    }

    @Transactional
    public RequirementChange record(String projectKey, String featureKey, NewChange change, Long recordedBy,
                                    String source, String tool) {
        Project project = projects.getByKey(projectKey);
        Feature feature = features.get(project.id(), featureKey);
        String summary = ProgressService.clean(change.summary());
        if (summary == null) {
            throw new BadRequestException("summary is required: what changed in the requirement");
        }
        String version = ProgressService.clean(change.requirementVersion());
        if (version != null && version.length() > 64) {
            throw new BadRequestException("requirementVersion is longer than 64 characters");
        }
        long id = jdbc.sql("""
                        insert into requirement_change(project_id, feature_id, summary, reason, requested_by, requirement_version,
                                                       recorded_by_person_id, source, tool)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""")
                .params(project.id(), feature.id(), summary, ProgressService.clean(change.reason()),
                        ProgressService.clean(change.requestedBy()), version, recordedBy, source, tool)
                .query(Long.class).single();
        if (version != null && !version.equals(feature.requirementVersion())) {
            features.update(project.key(), feature.key(),
                    new FeatureService.UpdateFeature(null, null, null, null, version, null), null);
        }
        events.publishEvent(new RequirementChanged(id, project.id(), feature.id(), recordedBy));
        return get(id);
    }

    /** A wrong record is retracted with a reason by whoever recorded it or the feature owner; it stays in history. */
    @Transactional
    public RequirementChange retract(long id, String note, Long actorPersonId) {
        RequirementChange c = get(id);
        if (ProgressService.clean(note) == null) {
            throw new BadRequestException("撤回需求变更记录需要写原因");
        }
        if (!c.status().equals("ACTIVE")) {
            throw new BadRequestException("这条记录已经撤回了");
        }
        if (actorPersonId != null) {
            Long owner = jdbc.sql("select owner_person_id from feature where id = ?").param(c.featureId())
                    .query(Long.class).optional().orElse(null);
            if (!Objects.equals(actorPersonId, c.recordedByPersonId()) && !Objects.equals(actorPersonId, owner)) {
                throw new ForbiddenException("只有记录人或 Feature 负责人可以撤回");
            }
        }
        jdbc.sql("""
                        update requirement_change set status = 'RETRACTED', retract_note = ?, updated_at = now(), version = version + 1
                        where id = ?""")
                .params(ProgressService.clean(note), id).update();
        return get(id);
    }

    public RequirementChange get(long id) {
        List<RequirementChange> rows = query("where c.id = :id", id, 1);
        if (rows.isEmpty()) {
            throw new NotFoundException("Requirement change " + id + " not found");
        }
        return rows.getFirst();
    }

    public List<RequirementChange> ofFeature(long featureId, int limit) {
        return query("where c.feature_id = :id", featureId, limit);
    }

    public List<RequirementChange> byIds(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(SELECT + " where c.id in (:ids)").param("ids", ids).query(this::map).list();
    }

    private static final String SELECT = """
            select c.id, c.project_id, c.feature_id, f.feature_key, f.name as feature_name, c.summary, c.reason, c.requested_by,
                   c.requirement_version, c.recorded_by_person_id, p.display_name, c.source, c.tool, c.status, c.retract_note,
                   c.created_at, c.version
            from requirement_change c
            join feature f on f.id = c.feature_id
            left join person p on p.id = c.recorded_by_person_id
            """;

    private List<RequirementChange> query(String where, long value, int limit) {
        return jdbc.sql(SELECT + where + " order by c.created_at desc, c.id desc limit :limit")
                .param("id", value).param("limit", Math.max(1, Math.min(limit, 200)))
                .query(this::map).list();
    }

    private RequirementChange map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new RequirementChange(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("feature_id"),
                rs.getString("feature_key"), rs.getString("feature_name"), rs.getString("summary"), rs.getString("reason"),
                rs.getString("requested_by"), rs.getString("requirement_version"), Sql.nullableLong(rs, "recorded_by_person_id"),
                rs.getString("display_name"), rs.getString("source"), rs.getString("tool"), rs.getString("status"),
                rs.getString("retract_note"), Sql.instant(rs, "created_at"), rs.getLong("version"));
    }
}
