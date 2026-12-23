package io.featureintel.git;

import io.featureintel.shared.NotFoundException;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Read API of the git module, used by other modules. */
@Service
public class GitQueries {

    /** One commit's change to one module, attributed to its author. */
    public record ModuleChange(long moduleId, long personId, String sha, Instant committedAt, int linesChanged) {
    }

    /** A review recorded through a "Reviewed-by:" trailer on a commit touching a module. */
    public record ModuleReview(long moduleId, long reviewerPersonId, String sha, Instant committedAt) {
    }

    /** A change on a branch that is not yet in any shared branch. */
    public record ExclusiveChange(long branchId, String sha, Long personId, Long moduleId, int linesChanged, Instant committedAt) {
    }

    private static final String REPO_COLUMNS = "id, project_id, name, location, local_path, default_branch, integration_branches, last_scanned_at, "
            + "last_scan_error";

    private final JdbcClient jdbc;

    GitQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<CodeRepository> repositories(long projectId) {
        return jdbc.sql("select " + REPO_COLUMNS + " from code_repository where project_id = ? order by name")
                .param(projectId).query(GitQueries::mapRepo).list();
    }

    public CodeRepository repository(long id) {
        return jdbc.sql("select " + REPO_COLUMNS + " from code_repository where id = ?")
                .param(id).query(GitQueries::mapRepo).optional()
                .orElseThrow(() -> new NotFoundException("Repository not found: " + id));
    }

    public Optional<CodeRepository> findRepository(long projectId, String nameOrPath) {
        return jdbc.sql("select " + REPO_COLUMNS + " from code_repository where project_id = ? and (name = ? or local_path = ? or location = ?)")
                .params(projectId, nameOrPath, nameOrPath, nameOrPath)
                .query(GitQueries::mapRepo).optional();
    }

    /** All registered repositories across projects (used to locate a developer's local clone). */
    public List<CodeRepository> allRepositories() {
        return jdbc.sql("select " + REPO_COLUMNS + " from code_repository order by id").query(GitQueries::mapRepo).list();
    }

    public List<Branch> branchesOfProject(long projectId) {
        return branches("r.project_id = ?", projectId);
    }

    public List<Branch> branchesOfRepository(long repositoryId) {
        return branches("b.repository_id = ?", repositoryId);
    }

    public Optional<Branch> findBranch(long repositoryId, String name) {
        return branches("b.repository_id = ? and b.name = ?", repositoryId, name).stream().findFirst();
    }

    private List<Branch> branches(String where, Object... params) {
        return jdbc.sql("""
                        select b.id, b.repository_id, r.name as repo_name, b.name, b.kind, b.head_sha, b.feature_key,
                               b.last_commit_at, b.deleted,
                               (select count(*) from branch_exclusive_commit x where x.branch_id = b.id) as exclusive_commits
                        from branch b join code_repository r on r.id = b.repository_id
                        where\s""" + where + " order by r.name, b.name")
                .params(params)
                .query((rs, i) -> new Branch(rs.getLong("id"), rs.getLong("repository_id"), rs.getString("repo_name"),
                        rs.getString("name"), BranchKind.valueOf(rs.getString("kind")), rs.getString("head_sha"),
                        rs.getString("feature_key"), Sql.instant(rs, "last_commit_at"), rs.getBoolean("deleted"),
                        rs.getInt("exclusive_commits")))
                .list();
    }

    public List<CodeModule> modules(long projectId) {
        return jdbc.sql("""
                        select m.id, m.repository_id, r.name as repo_name, m.path, m.name, m.kind
                        from code_module m join code_repository r on r.id = m.repository_id
                        where r.project_id = ? order by r.name, m.path""")
                .param(projectId).query(GitQueries::mapModule).list();
    }

    public List<CodeModule> modulesOfRepository(long repositoryId) {
        return jdbc.sql("""
                        select m.id, m.repository_id, r.name as repo_name, m.path, m.name, m.kind
                        from code_module m join code_repository r on r.id = m.repository_id
                        where m.repository_id = ? order by m.path""")
                .param(repositoryId).query(GitQueries::mapModule).list();
    }

    public CodeModule module(long moduleId) {
        return jdbc.sql("""
                        select m.id, m.repository_id, r.name as repo_name, m.path, m.name, m.kind
                        from code_module m join code_repository r on r.id = m.repository_id where m.id = ?""")
                .param(moduleId).query(GitQueries::mapModule).optional()
                .orElseThrow(() -> new NotFoundException("Module not found: " + moduleId));
    }

    /**
     * Non-merge commit changes per module with a known author, limited to shared history: commits that exist only on
     * personal branches do not change who owns a module (branch isolation).
     */
    public List<ModuleChange> moduleChanges(long repositoryId) {
        return jdbc.sql("""
                        select c.module_id, g.author_person_id, g.sha, g.committed_at, c.lines_added + c.lines_deleted as lines
                        from commit_module_change c join git_commit g on g.id = c.commit_id
                        where g.repository_id = ? and g.author_person_id is not null
                          and not exists (select 1 from branch_exclusive_commit e where e.commit_id = g.id)""")
                .param(repositoryId)
                .query((rs, i) -> new ModuleChange(rs.getLong("module_id"), rs.getLong("author_person_id"),
                        rs.getString("sha"), Sql.instant(rs, "committed_at"), rs.getInt("lines")))
                .list();
    }

    /** Reviews per module, limited to shared history like {@link #moduleChanges(long)}. */
    public List<ModuleReview> moduleReviews(long repositoryId) {
        return jdbc.sql("""
                        select c.module_id, cr.person_id, g.sha, g.committed_at
                        from commit_reviewer cr join git_commit g on g.id = cr.commit_id
                        join commit_module_change c on c.commit_id = g.id
                        where g.repository_id = ?
                          and not exists (select 1 from branch_exclusive_commit e where e.commit_id = g.id)""")
                .param(repositoryId)
                .query((rs, i) -> new ModuleReview(rs.getLong("module_id"), rs.getLong("person_id"),
                        rs.getString("sha"), Sql.instant(rs, "committed_at")))
                .list();
    }

    public List<CodeownersRule> codeowners(long repositoryId) {
        return jdbc.sql("select file_path, line_no, pattern, owners from codeowners_rule where repository_id = ? order by line_no")
                .param(repositoryId)
                .query((rs, i) -> new CodeownersRule(rs.getString("file_path"), rs.getInt("line_no"), rs.getString("pattern"),
                        Arrays.stream(rs.getString("owners").split(" ")).filter(s -> !s.isBlank()).toList(),
                        CodeownersRule.compile(rs.getString("pattern"))))
                .list();
    }

    /** Per-module changes of commits that exist only on non-shared branches. */
    public List<ExclusiveChange> exclusiveChanges(long repositoryId) {
        return jdbc.sql("""
                        select x.branch_id, g.sha, g.author_person_id, c.module_id,
                               coalesce(c.lines_added + c.lines_deleted, 0) as lines, g.committed_at
                        from branch_exclusive_commit x
                        join branch b on b.id = x.branch_id
                        join git_commit g on g.id = x.commit_id
                        left join commit_module_change c on c.commit_id = g.id
                        where b.repository_id = ?""")
                .param(repositoryId)
                .query((rs, i) -> new ExclusiveChange(rs.getLong("branch_id"), rs.getString("sha"),
                        Sql.nullableLong(rs, "author_person_id"), Sql.nullableLong(rs, "module_id"),
                        rs.getInt("lines"), Sql.instant(rs, "committed_at")))
                .list();
    }

    /** Number of not-yet-shared commits per author across the given branches. */
    public java.util.Map<Long, Integer> exclusiveCommitsByAuthor(java.util.Collection<Long> branchIds) {
        java.util.Map<Long, Integer> result = new java.util.HashMap<>();
        if (branchIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        select g.author_person_id, count(distinct g.id) as n
                        from branch_exclusive_commit x join git_commit g on g.id = x.commit_id
                        where x.branch_id in (:ids) and g.author_person_id is not null
                        group by g.author_person_id""")
                .param("ids", branchIds)
                .query(rs -> {
                    result.put(rs.getLong("author_person_id"), rs.getInt("n"));
                });
        return result;
    }

    static CodeRepository mapRepo(ResultSet rs, int i) throws SQLException {
        return new CodeRepository(rs.getLong("id"), rs.getLong("project_id"), rs.getString("name"), rs.getString("location"),
                rs.getString("local_path"), rs.getString("default_branch"),
                Arrays.stream(rs.getString("integration_branches").split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(),
                Sql.instant(rs, "last_scanned_at"), rs.getString("last_scan_error"));
    }

    static CodeModule mapModule(ResultSet rs, int i) throws SQLException {
        return new CodeModule(rs.getLong("id"), rs.getLong("repository_id"), rs.getString("repo_name"),
                rs.getString("path"), rs.getString("name"), rs.getString("kind"));
    }
}
