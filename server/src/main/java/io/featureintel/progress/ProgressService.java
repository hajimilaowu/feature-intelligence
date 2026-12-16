package io.featureintel.progress;

import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Progress notes: what was done, what comes next, what blocks, which decisions were made. */
@Service
public class ProgressService {

    static final int MAX_FIELD = 2000;

    /** Where and by whom a note is written; the harness resolves these from the developer's clone. */
    public record Origin(long projectId, Long featureId, Long personId, Long repositoryId, String branch,
                         String userEmail, String tool) {
    }

    public record NewEntry(String summary, String nextSteps, String blockers, String decisions) {
    }

    private final JdbcClient jdbc;

    ProgressService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public ProgressEntry record(Origin origin, NewEntry entry) {
        String summary = clean(entry.summary());
        if (summary == null) {
            throw new BadRequestException("summary is required: what was done in this piece of work");
        }
        long id = jdbc.sql("""
                        insert into feature_progress(project_id, feature_id, person_id, repository_id, branch_name, user_email,
                                                     tool, summary, next_steps, blockers, decisions)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""")
                .params(origin.projectId(), origin.featureId(), origin.personId(), origin.repositoryId(), origin.branch(),
                        origin.userEmail(), origin.tool(), summary, clean(entry.nextSteps()), clean(entry.blockers()),
                        clean(entry.decisions()))
                .query(Long.class).single();
        return get(id);
    }

    public ProgressEntry get(long id) {
        return query("where g.id = :id", "id", id, 1).getFirst();
    }

    public List<ProgressEntry> ofFeature(long featureId, int limit) {
        return query("where g.feature_id = :id", "id", featureId, limit);
    }

    public List<ProgressEntry> ofPerson(long projectId, long personId, int limit) {
        return query("where g.person_id = :id and g.project_id = " + projectId, "id", personId, limit);
    }

    /** Notes written on a branch before the server knew its feature are linked once a scan discovers it. */
    @Transactional
    public int linkBranch(long repositoryId, String branch, long featureId) {
        return jdbc.sql("update feature_progress set feature_id = ? where repository_id = ? and branch_name = ? and feature_id is null")
                .params(featureId, repositoryId, branch).update();
    }

    @Transactional
    public int linkPerson(long projectId, String email, long personId) {
        return jdbc.sql("update feature_progress set person_id = ? where project_id = ? and user_email = ? and person_id is null")
                .params(personId, projectId, email).update();
    }

    private List<ProgressEntry> query(String where, String param, long value, int limit) {
        return jdbc.sql("""
                        select g.id, f.feature_key, f.name as feature_name, g.person_id, p.display_name, r.name as repo_name,
                               g.branch_name, g.tool, g.summary, g.next_steps, g.blockers, g.decisions, g.created_at
                        from feature_progress g
                        left join feature f on f.id = g.feature_id
                        left join person p on p.id = g.person_id
                        left join code_repository r on r.id = g.repository_id
                        """ + where + " order by g.created_at desc, g.id desc limit :limit")
                .param(param, value).param("limit", Math.max(1, Math.min(limit, 200)))
                .query((rs, i) -> new ProgressEntry(rs.getLong("id"), rs.getString("feature_key"), rs.getString("feature_name"),
                        Sql.nullableLong(rs, "person_id"), rs.getString("display_name"), rs.getString("repo_name"),
                        rs.getString("branch_name"), rs.getString("tool"), rs.getString("summary"), rs.getString("next_steps"),
                        rs.getString("blockers"), rs.getString("decisions"), Sql.instant(rs, "created_at")))
                .list();
    }

    static String clean(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        if (t.length() > MAX_FIELD) {
            throw new BadRequestException("text is longer than " + MAX_FIELD + " characters; keep it to a short summary");
        }
        return t;
    }
}
