package io.featureintel.impact;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/** Read-only facts about an analysed integration change, for other modules (such as test suggestions). */
@Component
public class IntegrationChanges {

    public record ChangedPath(String path, Long moduleId, String modulePath) {
    }

    /**
     * @param featureKey the feature the change was attributed to, or null
     * @param files      what the change brought relative to its first parent
     */
    public record Facts(long eventId, long projectId, long repositoryId, String repository, String branch, String sha,
                        String title, String kind, String featureKey, List<ChangedPath> files) {
    }

    private final JdbcClient jdbc;
    private final ImpactService impact;

    IntegrationChanges(JdbcClient jdbc, ImpactService impact) {
        this.jdbc = jdbc;
        this.impact = impact;
    }

    public Optional<Facts> forEvent(long eventId) {
        record Row(long changeId, long projectId, long repositoryId, String repository, String branch, String sha,
                   String title, String kind, String featureKey) {
        }
        return jdbc.sql("""
                        select c.id as change_id, c.project_id, c.repository_id, r.name as repository, c.branch_name, c.sha,
                               c.title, e.kind, f.feature_key
                        from impact_event e
                        join integration_change c on c.id = e.change_id
                        join code_repository r on r.id = c.repository_id
                        left join feature f on f.id = e.feature_id
                        where e.id = ?""")
                .param(eventId)
                .query((rs, i) -> new Row(rs.getLong("change_id"), rs.getLong("project_id"), rs.getLong("repository_id"),
                        rs.getString("repository"), rs.getString("branch_name"), rs.getString("sha"), rs.getString("title"),
                        rs.getString("kind"), rs.getString("feature_key")))
                .optional()
                .map(r -> new Facts(eventId, r.projectId(), r.repositoryId(), r.repository(), r.branch(), r.sha(), r.title(),
                        r.kind(), r.featureKey(), impact.files(r.changeId()).stream()
                        .map(f -> new ChangedPath(f.path(), f.moduleId(), f.modulePath())).toList()));
    }
}
