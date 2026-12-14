package io.featureintel.git;

import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Scans a repository and persists branches, commits, module changes, reviews and CODEOWNERS.
 * Idempotent: commits are keyed by (repository, sha); branch state is upserted; derived
 * tables (exclusive commits, CODEOWNERS rules) are rebuilt.
 */
@Service
public class ScanService {

    private static final Logger log = LoggerFactory.getLogger(ScanService.class);

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final GitQueries queries;
    private final PersonService people;
    private final ProjectService projects;
    private final GitProperties properties;
    private final ApplicationEventPublisher events;
    private final GitScanner scanner = new GitScanner();

    ScanService(JdbcClient jdbc, JdbcTemplate template, GitQueries queries, PersonService people,
                ProjectService projects, GitProperties properties, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.template = template;
        this.queries = queries;
        this.people = people;
        this.projects = projects;
        this.properties = properties;
        this.events = events;
    }

    public BranchClassifier classifier() {
        return new BranchClassifier(properties.featureBranchPattern(), properties.mainBranches());
    }

    @Transactional
    public ScanReport scan(long repositoryId) {
        long started = System.currentTimeMillis();
        CodeRepository repo = queries.repository(repositoryId);
        // Lock the repository row so concurrent scans of the same repository serialise.
        jdbc.sql("select id from code_repository where id = ? for update").param(repositoryId).query(Long.class).single();

        if (RepositoryService.isRemote(repo.location())) {
            GitScanner.cloneOrFetch(repo.location(), Path.of(repo.localPath()));
        }

        BranchClassifier classifier = classifier();
        List<String> integration = repo.integrationBranches();
        List<String> preferred = new ArrayList<>(integration);
        preferred.addAll(properties.mainBranches());

        Set<String> known = new HashSet<>(jdbc.sql("select sha from git_commit where repository_id = ?")
                .param(repositoryId).query(String.class).list());

        GitScanner.Snapshot snap = scanner.scan(Path.of(repo.localPath()), known, preferred,
                name -> classifier.classify(name, integration).isShared());

        Map<String, Long> moduleIds = persistModules(repo, snap);
        int rules = persistCodeowners(repo, snap);
        persistCommits(repo, snap, moduleIds);
        int deleted = persistBranches(repo, snap, classifier);
        persistExclusiveCommits(repo, snap);

        jdbc.sql("update code_repository set last_scanned_at = now(), default_branch = ?, updated_at = now() where id = ?")
                .params(snap.referenceBranch(), repositoryId).update();

        events.publishEvent(new RepositoryScanned(repo.projectId(), repositoryId, snap.newCommits().size()));
        ScanReport report = new ScanReport(repositoryId, repo.name(), snap.referenceBranch(), snap.branches().size(), deleted,
                snap.newCommits().size(), moduleIds.size(), rules, System.currentTimeMillis() - started);
        log.info("Scanned {}: {}", repo.name(), report);
        return report;
    }

    @Transactional
    public List<ScanReport> scanProject(String projectKey) {
        long projectId = projects.getByKey(projectKey).id();
        return queries.repositories(projectId).stream().map(r -> scan(r.id())).toList();
    }

    private Map<String, Long> persistModules(CodeRepository repo, GitScanner.Snapshot snap) {
        for (ModuleDetector.DetectedModule m : ModuleDetector.detect(snap.files(), snap.rootPom())) {
            jdbc.sql("""
                            insert into code_module(repository_id, path, name, kind) values (?, ?, ?, ?)
                            on conflict (repository_id, path) do update set name = excluded.name, kind = excluded.kind""")
                    .params(repo.id(), m.path(), m.name(), m.kind()).update();
        }
        Map<String, Long> ids = new LinkedHashMap<>();
        jdbc.sql("select id, path from code_module where repository_id = ?").param(repo.id())
                .query(rs -> {
                    ids.put(rs.getString("path"), rs.getLong("id"));
                });
        return ids;
    }

    private int persistCodeowners(CodeRepository repo, GitScanner.Snapshot snap) {
        jdbc.sql("delete from codeowners_rule where repository_id = ?").param(repo.id()).update();
        if (snap.codeownersContent() == null) {
            return 0;
        }
        List<CodeownersRule> rules = CodeownersParser.parse(snap.codeownersFile(), snap.codeownersContent());
        template.batchUpdate("insert into codeowners_rule(repository_id, file_path, line_no, pattern, owners) values (?, ?, ?, ?, ?)",
                rules.stream().map(r -> new Object[]{repo.id(), r.file(), r.lineNo(), r.pattern(), String.join(" ", r.owners())}).toList());
        return rules.size();
    }

    private void persistCommits(CodeRepository repo, GitScanner.Snapshot snap, Map<String, Long> moduleIds) {
        Map<String, Long> identityCache = new HashMap<>();
        for (GitScanner.ScannedCommit c : snap.newCommits()) {
            Long authorId = c.authorEmail() == null || c.authorEmail().isBlank() ? null
                    : identityCache.computeIfAbsent(c.authorEmail().toLowerCase(Locale.ROOT),
                    e -> people.resolveIdentity(repo.projectId(), e, c.authorName()));
            Optional<Long> commitId = jdbc.sql("""
                            insert into git_commit(repository_id, sha, author_person_id, author_name, author_email, committed_at,
                                                   message, parent_count, lines_added, lines_deleted)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            on conflict (repository_id, sha) do nothing returning id""")
                    .params(repo.id(), c.sha(), authorId, c.authorName(), c.authorEmail(), Timestamp.from(c.committedAt()),
                            c.message(), c.parentCount(), c.linesAdded(), c.linesDeleted())
                    .query(Long.class).optional();
            if (commitId.isEmpty()) {
                continue;
            }
            Map<String, List<GitScanner.FileChange>> byModule = c.files().stream()
                    .collect(Collectors.groupingBy(f -> ModuleDetector.moduleFor(f.path(), moduleIds.keySet())));
            List<Object[]> rows = new ArrayList<>();
            byModule.forEach((path, files) -> rows.add(new Object[]{commitId.get(), moduleIds.get(path), files.size(),
                    files.stream().mapToInt(GitScanner.FileChange::linesAdded).sum(),
                    files.stream().mapToInt(GitScanner.FileChange::linesDeleted).sum()}));
            template.batchUpdate("""
                    insert into commit_module_change(commit_id, module_id, files_changed, lines_added, lines_deleted)
                    values (?, ?, ?, ?, ?) on conflict do nothing""", rows);
            for (String reviewer : c.reviewerEmails()) {
                long reviewerId = identityCache.computeIfAbsent(reviewer, e -> people.resolveIdentity(repo.projectId(), e, null));
                jdbc.sql("insert into commit_reviewer(commit_id, person_id) values (?, ?) on conflict do nothing")
                        .params(commitId.get(), reviewerId).update();
            }
        }
    }

    private int persistBranches(CodeRepository repo, GitScanner.Snapshot snap, BranchClassifier classifier) {
        Set<String> present = new HashSet<>();
        for (GitScanner.ScannedBranch b : snap.branches()) {
            present.add(b.name());
            BranchKind kind = classifier.classify(b.name(), repo.integrationBranches());
            String featureKey = kind == BranchKind.FEATURE ? classifier.extractFeatureKey(b.name()).orElse(null) : null;
            jdbc.sql("""
                            insert into branch(repository_id, name, kind, head_sha, feature_key, last_commit_at, deleted)
                            values (?, ?, ?, ?, ?, ?, false)
                            on conflict (repository_id, name) do update set kind = excluded.kind, head_sha = excluded.head_sha,
                                feature_key = excluded.feature_key, last_commit_at = excluded.last_commit_at, deleted = false,
                                updated_at = case when branch.head_sha <> excluded.head_sha or branch.deleted then now() else branch.updated_at end""")
                    .params(repo.id(), b.name(), kind.name(), b.headSha(), featureKey, Timestamp.from(b.lastCommitAt()))
                    .update();
        }
        List<String> existing = jdbc.sql("select name from branch where repository_id = ? and deleted = false")
                .param(repo.id()).query(String.class).list();
        int deleted = 0;
        for (String name : existing) {
            if (!present.contains(name)) {
                deleted += jdbc.sql("update branch set deleted = true, updated_at = now() where repository_id = ? and name = ?")
                        .params(repo.id(), name).update();
            }
        }
        return deleted;
    }

    private void persistExclusiveCommits(CodeRepository repo, GitScanner.Snapshot snap) {
        jdbc.sql("delete from branch_exclusive_commit where branch_id in (select id from branch where repository_id = ?)")
                .param(repo.id()).update();
        List<Object[]> rows = new ArrayList<>();
        Map<String, Long> branchIds = new HashMap<>();
        jdbc.sql("select id, name from branch where repository_id = ?").param(repo.id())
                .query(rs -> {
                    branchIds.put(rs.getString("name"), rs.getLong("id"));
                });
        Map<String, Long> commitIds = new HashMap<>();
        jdbc.sql("select id, sha from git_commit where repository_id = ?").param(repo.id())
                .query(rs -> {
                    commitIds.put(rs.getString("sha"), rs.getLong("id"));
                });
        snap.exclusiveCommitsByBranch().forEach((branch, shas) -> {
            Long branchId = branchIds.get(branch);
            for (String sha : shas) {
                Long commitId = commitIds.get(sha);
                if (branchId != null && commitId != null) {
                    rows.add(new Object[]{branchId, commitId});
                }
            }
        });
        template.batchUpdate("insert into branch_exclusive_commit(branch_id, commit_id) values (?, ?) on conflict do nothing", rows);
    }
}
