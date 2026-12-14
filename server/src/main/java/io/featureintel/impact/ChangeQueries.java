package io.featureintel.impact;

import io.featureintel.shared.Json;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Builds {@link Views.ChangeView}s for analysed integration changes. */
@Component
class ChangeQueries {

    private static final String SELECT = """
            select e.id as event_id, e.kind, e.status, e.duplicate_of_id, e.reverts_event_id, e.modules,
                   c.repository_id, r.name as repository, c.branch_name, c.sha, c.title, c.source_branch,
                   c.author_person_id, coalesce(p.display_name, c.author_name) as author_name,
                   coalesce(p.primary_email, c.author_email) as author_email, c.committed_at,
                   f.feature_key, f.name as feature_name,
                   (select count(*) from integration_change_file x where x.change_id = c.id) as files,
                   (select coalesce(sum(x.lines_added), 0) from integration_change_file x where x.change_id = c.id) as lines_added,
                   (select coalesce(sum(x.lines_deleted), 0) from integration_change_file x where x.change_id = c.id) as lines_deleted
            from impact_event e
            join integration_change c on c.id = e.change_id
            join code_repository r on r.id = c.repository_id
            left join person p on p.id = c.author_person_id
            left join feature f on f.id = e.feature_id
            """;

    private record Row(long eventId, String kind, String status, Long duplicateOf, Long reverts, List<String> modules,
                       long repositoryId, String repository, String branch, String sha, String title, String sourceBranch,
                       Long authorId, String authorName, String authorEmail, Instant committedAt, String featureKey,
                       String featureName, int files, int linesAdded, int linesDeleted) {
    }

    private final JdbcClient jdbc;
    private final CiStatusService ci;

    ChangeQueries(JdbcClient jdbc, CiStatusService ci) {
        this.jdbc = jdbc;
        this.ci = ci;
    }

    List<Views.ChangeView> recent(long projectId, int limit) {
        return build(jdbc.sql(SELECT + " where e.project_id = ? order by c.committed_at desc, e.id desc limit ?")
                .params(projectId, limit).query(this::row).list());
    }

    Map<Long, Views.ChangeView> byEventIds(Collection<Long> eventIds) {
        if (eventIds.isEmpty()) {
            return Map.of();
        }
        return build(jdbc.sql(SELECT + " where e.id in (:ids)").param("ids", new ArrayList<>(new HashSet<>(eventIds)))
                .query(this::row).list()).stream()
                .collect(Collectors.toMap(Views.ChangeView::eventId, v -> v));
    }

    private List<Views.ChangeView> build(List<Row> rows) {
        Map<Long, Map<String, Views.Ci>> ciByRepo = new HashMap<>();
        rows.stream().collect(Collectors.groupingBy(Row::repositoryId, Collectors.mapping(Row::sha, Collectors.toSet())))
                .forEach((repo, shas) -> ciByRepo.put(repo, ci.checks(repo, shas)));
        Map<Long, Map<String, Integer>> counts = new HashMap<>();
        if (!rows.isEmpty()) {
            jdbc.sql("select impact_event_id, status, count(*) as n from notification where impact_event_id in (:ids) group by 1, 2")
                    .param("ids", rows.stream().map(Row::eventId).toList())
                    .query((rs, i) -> counts.computeIfAbsent(rs.getLong(1), k -> new TreeMap<>())
                            .put(rs.getString(2), rs.getInt(3)))
                    .list();
        }
        return rows.stream().map(r -> new Views.ChangeView(r.eventId(), r.kind(), r.status(), r.repository(), r.branch(),
                r.sha(), r.title(), r.sourceBranch(),
                r.authorId() == null && r.authorName() == null ? null
                        : new Views.PersonRef(r.authorId() == null ? 0 : r.authorId(), r.authorName(), r.authorEmail()),
                r.committedAt(), r.featureKey(), r.featureName(), r.modules(), r.files(), r.linesAdded(), r.linesDeleted(),
                ciByRepo.get(r.repositoryId()).get(r.sha()), r.duplicateOf(), r.reverts(),
                counts.getOrDefault(r.eventId(), Map.of()))).toList();
    }

    private Row row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Row(rs.getLong("event_id"), rs.getString("kind"), rs.getString("status"),
                Sql.nullableLong(rs, "duplicate_of_id"), Sql.nullableLong(rs, "reverts_event_id"),
                Json.read(rs.getString("modules"), new TypeReference<List<String>>() {
                }), rs.getLong("repository_id"), rs.getString("repository"), rs.getString("branch_name"),
                rs.getString("sha"), rs.getString("title"), rs.getString("source_branch"),
                Sql.nullableLong(rs, "author_person_id"), rs.getString("author_name"), rs.getString("author_email"),
                Sql.instant(rs, "committed_at"), rs.getString("feature_key"), rs.getString("feature_name"),
                rs.getInt("files"), rs.getInt("lines_added"), rs.getInt("lines_deleted"));
    }
}
