package io.featureintel.feature;

import io.featureintel.git.*;
import io.featureintel.people.PersonService;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.*;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Feature lifecycle. Features are created by hand or discovered from branch names; branches and
 * modules are linked automatically from git history, and every link records its source and
 * confirmation state. Inferred links a human removed are kept as REJECTED so they are not re-added.
 */
@Service
public class FeatureService {

    private static final Pattern KEY = Pattern.compile("[A-Z][A-Z0-9]*-\\d+");

    public record CreateFeature(String key, String name, String description, Long domainId, Long ownerPersonId,
                                FeatureStatus status) {
    }

    public record UpdateFeature(String name, String description, Long domainId, FeatureStatus status,
                                String requirementVersion, String designVersion) {
    }

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final PersonService people;
    private final GitQueries git;
    private final FeatureProperties properties;

    FeatureService(JdbcClient jdbc, ProjectService projects, PersonService people, GitQueries git,
                   FeatureProperties properties) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.people = people;
        this.git = git;
        this.properties = properties;
    }

    // ---------------------------------------------------------------- queries

    public List<Feature> list(long projectId) {
        return jdbc.sql(SELECT + " where f.project_id = ? order by f.feature_key").param(projectId).query(FeatureService::map).list();
    }

    public Optional<Feature> find(long projectId, String key) {
        return jdbc.sql(SELECT + " where f.project_id = ? and f.feature_key = ?")
                .params(projectId, normalizeKey(key)).query(FeatureService::map).optional();
    }

    public Feature get(long projectId, String key) {
        return find(projectId, key).orElseThrow(() -> new NotFoundException("Feature not found: " + key));
    }

    public FeatureDetail detail(String projectKey, String key) {
        return detail(get(projects.getByKey(projectKey).id(), key));
    }

    public FeatureDetail detail(Feature f) {
        List<FeatureDetail.BranchLink> branches = jdbc.sql("""
                        select fb.id, b.id as branch_id, r.id as repo_id, r.name as repo_name, b.name, b.kind, b.head_sha, b.deleted,
                               b.last_commit_at, fb.source, fb.confirmation_status,
                               (select count(*) from branch_exclusive_commit x where x.branch_id = b.id) as exclusive_commits
                        from feature_branch fb join branch b on b.id = fb.branch_id join code_repository r on r.id = b.repository_id
                        where fb.feature_id = ? order by r.name, b.name""")
                .param(f.id())
                .query((rs, i) -> new FeatureDetail.BranchLink(rs.getLong("id"), rs.getLong("branch_id"), rs.getLong("repo_id"),
                        rs.getString("repo_name"), rs.getString("name"), BranchKind.valueOf(rs.getString("kind")),
                        rs.getString("head_sha"), rs.getBoolean("deleted"), rs.getInt("exclusive_commits"),
                        Sql.instant(rs, "last_commit_at"), Source.valueOf(rs.getString("source")),
                        Confirmation.valueOf(rs.getString("confirmation_status"))))
                .list();
        List<FeatureDetail.ModuleLink> modules = jdbc.sql("""
                        select fm.id, m.id as module_id, r.name as repo_name, m.path, m.name, fm.source, fm.confirmation_status, fm.evidence
                        from feature_module fm join code_module m on m.id = fm.module_id join code_repository r on r.id = m.repository_id
                        where fm.feature_id = ? order by r.name, m.path""")
                .param(f.id())
                .query((rs, i) -> new FeatureDetail.ModuleLink(rs.getLong("id"), rs.getLong("module_id"), rs.getString("repo_name"),
                        rs.getString("path"), rs.getString("name"), Source.valueOf(rs.getString("source")),
                        Confirmation.valueOf(rs.getString("confirmation_status")), Json.readMap(rs.getString("evidence"))))
                .list();
        List<FeatureDetail.DependencyLink> dependsOn = dependencies(
                "d.feature_id = ? ", "d.depends_on_feature_id", f.id());
        List<FeatureDetail.DependencyLink> dependedBy = dependencies(
                "d.depends_on_feature_id = ? ", "d.feature_id", f.id());
        List<FeatureDetail.Baseline> baselines = jdbc.sql("""
                        select id, captured_at, requirement_version, design_version, branch_heads, dependency_keys, note
                        from feature_baseline where feature_id = ? order by captured_at desc, id desc""")
                .param(f.id())
                .query((rs, i) -> new FeatureDetail.Baseline(rs.getLong("id"), Sql.instant(rs, "captured_at"),
                        rs.getString("requirement_version"), rs.getString("design_version"),
                        Json.read(rs.getString("branch_heads"), new TypeReference<List<Map<String, Object>>>() {
                        }),
                        Json.read(rs.getString("dependency_keys"), new TypeReference<List<String>>() {
                        }),
                        rs.getString("note")))
                .list();
        return new FeatureDetail(f, branches, modules, dependsOn, dependedBy, baselines);
    }

    private List<FeatureDetail.DependencyLink> dependencies(String where, String otherColumn, long featureId) {
        return jdbc.sql("select d.id, o.feature_key, o.name, d.description, d.source, d.confirmation_status "
                        + "from feature_dependency d join feature o on o.id = " + otherColumn
                        + " where " + where + "and d.confirmation_status <> 'REJECTED' order by o.feature_key")
                .param(featureId)
                .query((rs, i) -> new FeatureDetail.DependencyLink(rs.getLong("id"), rs.getString("feature_key"),
                        rs.getString("name"), rs.getString("description"), Source.valueOf(rs.getString("source")),
                        Confirmation.valueOf(rs.getString("confirmation_status"))))
                .list();
    }

    // ---------------------------------------------------------------- commands

    @Transactional
    public Feature create(String projectKey, CreateFeature cmd) {
        Project project = projects.getByKey(projectKey);
        String key = normalizeKey(cmd.key());
        if (!KEY.matcher(key).matches()) {
            throw new BadRequestException("Feature key must look like FT-001");
        }
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new BadRequestException("Feature name is required");
        }
        validateDomain(project.id(), cmd.domainId());
        validatePerson(project.id(), cmd.ownerPersonId());
        FeatureStatus status = cmd.status() == null ? FeatureStatus.ACTIVE : cmd.status();

        Optional<Feature> existing = find(project.id(), key);
        if (existing.isPresent()) {
            Feature f = existing.get();
            if (f.confirmation() != Confirmation.INFERRED) {
                throw new org.springframework.dao.DuplicateKeyException("Feature exists: " + key);
            }
            // Adopt the auto-discovered draft: the human's input wins.
            jdbc.sql("""
                            update feature set name = ?, description = ?, domain_id = ?, status = ?,
                                source = 'MANUAL', confirmation_status = 'CONFIRMED', updated_at = now(), version = version + 1
                            where id = ?""")
                    .params(cmd.name(), cmd.description(), cmd.domainId(), status.name(), f.id()).update();
        } else {
            jdbc.sql("""
                            insert into feature(project_id, feature_key, name, description, domain_id, status, source, confirmation_status)
                            values (?, ?, ?, ?, ?, ?, 'MANUAL', 'CONFIRMED')""")
                    .params(project.id(), key, cmd.name(), cmd.description(), cmd.domainId(), status.name()).update();
        }
        if (cmd.ownerPersonId() != null) {
            setOwner(project.id(), key, cmd.ownerPersonId());
        }
        return get(project.id(), key);
    }

    @Transactional
    public Feature update(String projectKey, String key, UpdateFeature cmd, Long expectedVersion) {
        Project project = projects.getByKey(projectKey);
        Feature f = get(project.id(), key);
        if (expectedVersion != null && expectedVersion != f.version()) {
            throw new org.springframework.dao.OptimisticLockingFailureException("Feature was modified by someone else");
        }
        validateDomain(project.id(), cmd.domainId());
        jdbc.sql("""
                        update feature set name = coalesce(?, name), description = coalesce(?, description),
                            domain_id = coalesce(?, domain_id), status = coalesce(?, status),
                            requirement_version = coalesce(?, requirement_version), design_version = coalesce(?, design_version),
                            updated_at = now(), version = version + 1
                        where id = ?""")
                .params(cmd.name(), cmd.description(), cmd.domainId(), cmd.status() == null ? null : cmd.status().name(),
                        cmd.requirementVersion(), cmd.designVersion(), f.id())
                .update();
        return get(project.id(), key);
    }

    /** Confirms an auto-discovered feature (DRAFT becomes ACTIVE). */
    @Transactional
    public Feature confirm(String projectKey, String key) {
        Project project = projects.getByKey(projectKey);
        Feature f = get(project.id(), key);
        jdbc.sql("""
                        update feature set confirmation_status = 'CONFIRMED',
                            status = case when status = 'DRAFT' then 'ACTIVE' else status end,
                            updated_at = now(), version = version + 1 where id = ?""")
                .param(f.id()).update();
        return get(project.id(), key);
    }

    @Transactional
    public Feature assignOwner(String projectKey, String key, long personId) {
        Project project = projects.getByKey(projectKey);
        validatePerson(project.id(), personId);
        setOwner(project.id(), key, personId);
        return get(project.id(), key);
    }

    @Transactional
    public Feature confirmOwner(String projectKey, String key) {
        Project project = projects.getByKey(projectKey);
        Feature f = get(project.id(), key);
        if (f.ownerPersonId() == null) {
            throw new BadRequestException("Feature has no owner to confirm");
        }
        jdbc.sql("update feature set owner_confirmation = 'CONFIRMED', updated_at = now(), version = version + 1 where id = ?")
                .param(f.id()).update();
        return get(project.id(), key);
    }

    private void setOwner(long projectId, String key, long personId) {
        jdbc.sql("""
                        update feature set owner_person_id = ?, owner_source = 'MANUAL', owner_confirmation = 'CONFIRMED',
                            updated_at = now(), version = version + 1
                        where project_id = ? and feature_key = ?""")
                .params(personId, projectId, normalizeKey(key)).update();
    }

    @Transactional
    public FeatureDetail linkBranch(String projectKey, String key, long repositoryId, String branchName) {
        Project project = projects.getByKey(projectKey);
        Feature f = get(project.id(), key);
        CodeRepository repo = git.repository(repositoryId);
        if (repo.projectId() != project.id()) {
            throw new BadRequestException("Repository belongs to another project");
        }
        Branch branch = git.findBranch(repositoryId, branchName)
                .orElseThrow(() -> new NotFoundException("Branch not found (scan the repository first): " + branchName));
        jdbc.sql("""
                        insert into feature_branch(feature_id, branch_id, source, confirmation_status) values (?, ?, 'MANUAL', 'CONFIRMED')
                        on conflict (feature_id, branch_id) do update set source = 'MANUAL', confirmation_status = 'CONFIRMED'""")
                .params(f.id(), branch.id()).update();
        linkModulesFromHistory(project.id(), repositoryId);
        return detail(get(project.id(), key));
    }

    @Transactional
    public FeatureDetail unlinkBranch(String projectKey, String key, long linkId) {
        Feature f = get(projects.getByKey(projectKey).id(), key);
        removeOrReject("feature_branch", f.id(), linkId);
        return detail(f);
    }

    @Transactional
    public FeatureDetail linkModule(String projectKey, String key, long moduleId) {
        Project project = projects.getByKey(projectKey);
        Feature f = get(project.id(), key);
        CodeModule module = git.module(moduleId);
        if (git.repository(module.repositoryId()).projectId() != project.id()) {
            throw new BadRequestException("Module belongs to another project");
        }
        jdbc.sql("""
                        insert into feature_module(feature_id, module_id, source, confirmation_status) values (?, ?, 'MANUAL', 'CONFIRMED')
                        on conflict (feature_id, module_id) do update set confirmation_status = 'CONFIRMED', updated_at = now()""")
                .params(f.id(), moduleId).update();
        return detail(f);
    }

    @Transactional
    public FeatureDetail unlinkModule(String projectKey, String key, long linkId) {
        Feature f = get(projects.getByKey(projectKey).id(), key);
        removeOrReject("feature_module", f.id(), linkId);
        return detail(f);
    }

    @Transactional
    public FeatureDetail addDependency(String projectKey, String key, String dependsOnKey, String description) {
        Project project = projects.getByKey(projectKey);
        Feature f = get(project.id(), key);
        Feature target = get(project.id(), dependsOnKey);
        if (f.id() == target.id()) {
            throw new BadRequestException("A feature cannot depend on itself");
        }
        jdbc.sql("""
                        insert into feature_dependency(feature_id, depends_on_feature_id, description, source, confirmation_status)
                        values (?, ?, ?, 'MANUAL', 'CONFIRMED')
                        on conflict (feature_id, depends_on_feature_id) do update set description = excluded.description,
                            source = 'MANUAL', confirmation_status = 'CONFIRMED'""")
                .params(f.id(), target.id(), description).update();
        return detail(f);
    }

    @Transactional
    public FeatureDetail removeDependency(String projectKey, String key, long linkId) {
        Feature f = get(projects.getByKey(projectKey).id(), key);
        removeOrReject("feature_dependency", f.id(), linkId);
        return detail(f);
    }

    /** Records the current state (branch heads, dependency keys, document versions) as a version baseline. */
    @Transactional
    public FeatureDetail captureBaseline(String projectKey, String key, String note) {
        Feature f = get(projects.getByKey(projectKey).id(), key);
        FeatureDetail d = detail(f);
        List<Map<String, Object>> heads = d.branches().stream()
                .filter(b -> !b.deleted() && b.confirmation() != Confirmation.REJECTED)
                .map(b -> Map.<String, Object>of("repository", b.repositoryName(), "branch", b.branchName(), "head", b.headSha()))
                .toList();
        List<String> deps = d.dependsOn().stream().map(FeatureDetail.DependencyLink::featureKey).toList();
        jdbc.sql("""
                        insert into feature_baseline(feature_id, requirement_version, design_version, branch_heads, dependency_keys, note)
                        values (?, ?, ?, ?, ?, ?)""")
                .params(f.id(), f.requirementVersion(), f.designVersion(), Json.write(heads), Json.write(deps), note)
                .update();
        return detail(f);
    }

    /** Inferred links are kept as REJECTED (so re-scans do not add them back); manual links are deleted. */
    private void removeOrReject(String table, long featureId, long linkId) {
        String source = jdbc.sql("select source from " + table + " where id = ? and feature_id = ?")
                .params(linkId, featureId).query(String.class).optional()
                .orElseThrow(() -> new NotFoundException("Link not found: " + linkId));
        if (Source.MANUAL.name().equals(source)) {
            jdbc.sql("delete from " + table + " where id = ?").param(linkId).update();
        } else {
            jdbc.sql("update " + table + " set confirmation_status = 'REJECTED' where id = ?").param(linkId).update();
        }
    }

    // ---------------------------------------------------------------- automatic linking

    /** Runs after the git module persisted a scan (ownership inference runs independently). */
    @EventListener
    @Order(10)
    void on(RepositoryScanned event) {
        autoLink(event.projectId(), event.repositoryId());
    }

    @Transactional
    public void autoLink(long projectId, long repositoryId) {
        for (Branch b : git.branchesOfRepository(repositoryId)) {
            if (b.kind() != BranchKind.FEATURE || b.featureKey() == null || b.deleted()) {
                continue;
            }
            Feature f = find(projectId, b.featureKey()).orElseGet(() -> discover(projectId, b));
            jdbc.sql("""
                            insert into feature_branch(feature_id, branch_id, source, confirmation_status)
                            values (?, ?, 'BRANCH_NAME', 'INFERRED') on conflict (feature_id, branch_id) do nothing""")
                    .params(f.id(), b.id()).update();
        }
        linkModulesFromHistory(projectId, repositoryId);
        linkFromCommitMessages(projectId, repositoryId);
        inferOwners(projectId);
    }

    /**
     * Teams that commit straight to develop leave no feature branches, but they do write the ticket in the commit
     * message ("HR-42 岗位管理：岗位列表接口"). Those commits on the shared branches become the feature's history: the
     * feature is created when its prefix is known, named after its first commit, and linked to the modules it touched.
     */
    private void linkFromCommitMessages(long projectId, long repositoryId) {
        Set<String> prefixes = new HashSet<>(properties.keyPrefixes());
        if (prefixes.isEmpty()) {
            list(projectId).forEach(f -> prefixes.add(f.key().substring(0, f.key().lastIndexOf('-'))));
        }
        if (prefixes.isEmpty()) {
            return;
        }
        record Row(String sha, String message, Instant at, Long moduleId, String modulePath, int lines) {
        }
        List<Row> rows = jdbc.sql("""
                        select g.sha, g.message, g.committed_at, c.module_id, m.path,
                               coalesce(c.lines_added, 0) + coalesce(c.lines_deleted, 0) as lines
                        from git_commit g
                        left join commit_module_change c on c.commit_id = g.id
                        left join code_module m on m.id = c.module_id
                        where g.repository_id = ? and g.parent_count < 2 and g.message ~ '[A-Z][A-Z0-9]*-[0-9]+'
                          and not exists (select 1 from branch_exclusive_commit x where x.commit_id = g.id)
                        order by g.committed_at""")
                .param(repositoryId)
                .query((rs, i) -> new Row(rs.getString("sha"), rs.getString("message"), Sql.instant(rs, "committed_at"),
                        Sql.nullableLong(rs, "module_id"), rs.getString("path"), rs.getInt("lines")))
                .list();
        record Key(String featureKey, long moduleId) {
        }
        Map<String, String> firstTitle = new LinkedHashMap<>();
        Map<Key, Set<String>> commits = new HashMap<>();
        Map<Key, Integer> lines = new HashMap<>();
        for (Row r : rows) {
            String title = r.message() == null ? "" : r.message().lines().findFirst().orElse("").strip();
            var m = KEY.matcher(title);
            Set<String> keys = new LinkedHashSet<>();
            while (m.find()) {
                String key = m.group();
                if (prefixes.contains(key.substring(0, key.lastIndexOf('-')))) {
                    keys.add(key);
                }
            }
            for (String key : keys) {
                firstTitle.putIfAbsent(key, title);
                if (r.moduleId() != null && !".".equals(r.modulePath())) {
                    Key k = new Key(key, r.moduleId());
                    commits.computeIfAbsent(k, x -> new TreeSet<>()).add(r.sha());
                    lines.merge(k, r.lines(), Integer::sum);
                }
            }
        }
        firstTitle.forEach((key, title) -> jdbc.sql("""
                        insert into feature(project_id, feature_key, name, status, source, confirmation_status)
                        values (?, ?, ?, 'DRAFT', 'COMMIT_MESSAGE', 'INFERRED') on conflict (project_id, feature_key) do nothing""")
                .params(projectId, key, nameFromCommit(title, key)).update());
        commits.forEach((k, shas) -> {
            Feature f = get(projectId, k.featureKey());
            Map<String, Object> evidence = Map.of("commits", shas.size(), "linesChanged", lines.get(k),
                    "sampleCommits", shas.stream().limit(5).map(s -> s.substring(0, 10)).toList());
            jdbc.sql("""
                            insert into feature_module(feature_id, module_id, source, confirmation_status, evidence)
                            values (?, ?, 'COMMIT_MESSAGE', 'INFERRED', ?)
                            on conflict (feature_id, module_id) do update set evidence = excluded.evidence, updated_at = now()
                            where feature_module.source = 'COMMIT_MESSAGE'""")
                    .params(f.id(), k.moduleId(), Json.write(evidence)).update();
        });
    }

    /** "HR-42 岗位管理：岗位列表接口" → "岗位管理：岗位列表接口"; a conventional prefix such as "feat:" is dropped. */
    static String nameFromCommit(String title, String key) {
        String name = title.replace(key, " ").replaceAll("^\\s*(\\[\\s*]|\\(\\s*\\))?\\s*", "")
                .replaceAll("^(feat|fix|chore|refactor|perf|docs|test|style|build|ci)(\\([^)]*\\))?!?:\\s*", "")
                .replaceAll("^[\\s:：#\\-_\\[\\]()]+", "").replaceAll("\\s+", " ").strip();
        if (name.isEmpty()) {
            return key;
        }
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    private Feature discover(long projectId, Branch b) {
        jdbc.sql("""
                        insert into feature(project_id, feature_key, name, status, source, confirmation_status)
                        values (?, ?, ?, 'DRAFT', 'BRANCH_NAME', 'INFERRED') on conflict (project_id, feature_key) do nothing""")
                .params(projectId, b.featureKey(), BranchClassifier.nameFromBranch(b.name(), b.featureKey()))
                .update();
        return get(projectId, b.featureKey());
    }

    /** Modules touched by not-yet-shared commits of a feature's branches are linked to the feature. */
    private void linkModulesFromHistory(long projectId, long repositoryId) {
        Map<Long, Long> featureByBranch = new HashMap<>();
        jdbc.sql("""
                        select fb.branch_id, fb.feature_id from feature_branch fb join feature f on f.id = fb.feature_id
                        where f.project_id = ? and fb.confirmation_status <> 'REJECTED'""")
                .param(projectId)
                .query(rs -> {
                    featureByBranch.put(rs.getLong("branch_id"), rs.getLong("feature_id"));
                });
        Map<Long, String> modulePath = new HashMap<>();
        git.modulesOfRepository(repositoryId).forEach(m -> modulePath.put(m.id(), m.path()));

        record Key(long featureId, long moduleId) {
        }
        Map<Key, Set<String>> commits = new HashMap<>();
        Map<Key, Integer> lines = new HashMap<>();
        for (GitQueries.ExclusiveChange c : git.exclusiveChanges(repositoryId)) {
            Long featureId = featureByBranch.get(c.branchId());
            if (featureId == null || c.moduleId() == null || ".".equals(modulePath.get(c.moduleId()))) {
                continue;
            }
            Key k = new Key(featureId, c.moduleId());
            commits.computeIfAbsent(k, x -> new TreeSet<>()).add(c.sha());
            lines.merge(k, c.linesChanged(), Integer::sum);
        }
        commits.forEach((k, shas) -> {
            Map<String, Object> evidence = Map.of("commits", shas.size(), "linesChanged", lines.get(k),
                    "sampleCommits", shas.stream().limit(5).map(s -> s.substring(0, 10)).toList());
            jdbc.sql("""
                            insert into feature_module(feature_id, module_id, source, confirmation_status, evidence)
                            values (?, ?, 'COMMIT_HISTORY', 'INFERRED', ?)
                            on conflict (feature_id, module_id) do update set evidence = excluded.evidence, updated_at = now()
                            where feature_module.source = 'COMMIT_HISTORY'""")
                    .params(k.featureId(), k.moduleId(), Json.write(evidence)).update();
        });
    }

    /** Owner of a feature without a human-assigned owner: the author with most not-yet-shared commits on its branches. */
    private void inferOwners(long projectId) {
        for (Feature f : list(projectId)) {
            if (f.ownerSource() == Source.MANUAL || f.ownerConfirmation() == Confirmation.CONFIRMED) {
                continue;
            }
            List<Long> branchIds = jdbc.sql("select branch_id from feature_branch where feature_id = ? and confirmation_status <> 'REJECTED'")
                    .param(f.id()).query(Long.class).list();
            Map<Long, Integer> authors = git.exclusiveCommitsByAuthor(branchIds);
            if (authors.isEmpty()) {
                // No feature branch: whoever wrote most of the commits naming the feature on the shared branch.
                authors = commitMessageAuthors(projectId, f.key());
            }
            authors.entrySet().stream()
                    .max(Comparator.<Map.Entry<Long, Integer>>comparingInt(Map.Entry::getValue).thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                    .ifPresent(top -> jdbc.sql("""
                                    update feature set owner_person_id = ?, owner_source = 'COMMIT_HISTORY', owner_confirmation = 'INFERRED',
                                        updated_at = case when owner_person_id is distinct from ? then now() else updated_at end
                                    where id = ?""")
                            .params(top.getKey(), top.getKey(), f.id()).update());
        }
    }

    private Map<Long, Integer> commitMessageAuthors(long projectId, String key) {
        Map<Long, Integer> authors = new HashMap<>();
        jdbc.sql("""
                        select g.author_person_id, count(*) as n
                        from git_commit g join code_repository r on r.id = g.repository_id
                        where r.project_id = ? and g.author_person_id is not null and g.parent_count < 2
                          and g.message ~ ('(^|[^A-Za-z0-9])' || ? || '([^0-9]|$)')
                          and not exists (select 1 from branch_exclusive_commit x where x.commit_id = g.id)
                        group by g.author_person_id""")
                .params(projectId, key)
                .query(rs -> {
                    authors.put(rs.getLong("author_person_id"), rs.getInt("n"));
                });
        return authors;
    }

    // ---------------------------------------------------------------- helpers

    private void validateDomain(long projectId, Long domainId) {
        if (domainId != null && projects.findDomain(projectId, domainId).isEmpty()) {
            throw new BadRequestException("Unknown domain: " + domainId);
        }
    }

    private void validatePerson(long projectId, Long personId) {
        if (personId != null && people.get(personId).projectId() != projectId) {
            throw new BadRequestException("Person belongs to another project");
        }
    }

    static String normalizeKey(String key) {
        return key == null ? "" : key.trim().toUpperCase(Locale.ROOT);
    }

    private static final String SELECT = """
            select f.id, f.project_id, f.feature_key, f.name, f.description, f.domain_id, d.name as domain_name, f.status,
                   f.owner_person_id, f.owner_source, f.owner_confirmation, f.requirement_version, f.design_version,
                   f.source, f.confirmation_status, f.created_at, f.updated_at, f.version
            from feature f left join business_domain d on d.id = f.domain_id""";

    private static Feature map(ResultSet rs, int i) throws SQLException {
        String ownerSource = rs.getString("owner_source");
        String ownerConfirmation = rs.getString("owner_confirmation");
        return new Feature(rs.getLong("id"), rs.getLong("project_id"), rs.getString("feature_key"), rs.getString("name"),
                rs.getString("description"), Sql.nullableLong(rs, "domain_id"), rs.getString("domain_name"),
                FeatureStatus.valueOf(rs.getString("status")), Sql.nullableLong(rs, "owner_person_id"),
                ownerSource == null ? null : Source.valueOf(ownerSource),
                ownerConfirmation == null ? null : Confirmation.valueOf(ownerConfirmation),
                rs.getString("requirement_version"), rs.getString("design_version"),
                Source.valueOf(rs.getString("source")), Confirmation.valueOf(rs.getString("confirmation_status")),
                Sql.instant(rs, "created_at"), Sql.instant(rs, "updated_at"), rs.getLong("version"));
    }
}
