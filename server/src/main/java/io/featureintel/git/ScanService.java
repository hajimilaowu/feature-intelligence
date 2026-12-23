package io.featureintel.git;

import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Scans a repository and persists branches, commits, module changes, reviews and CODEOWNERS.
 * Idempotent: commits are keyed by (repository, sha); branch state is upserted; derived
 * tables (exclusive commits, CODEOWNERS rules) are rebuilt.
 */
@Service
public class ScanService {

    private static final Logger log = LoggerFactory.getLogger(ScanService.class);
    /** Upper bound of changes read per integration branch per scan (a force-push could otherwise flood). */
    static final int MAX_CHANGES_PER_SCAN = 200;
    private static final Pattern REVERTS = Pattern.compile("This reverts commit ([0-9a-f]{7,64})");
    private static final List<Pattern> MERGED_BRANCH = List.of(
            Pattern.compile("^Merge pull request #\\d+ from [^/\\s]+/(\\S+)"),
            Pattern.compile("^Merge (?:remote-tracking )?branch '([^']+)'"),
            Pattern.compile("^Merge branch \"([^\"]+)\""));
    private static final Pattern KEY_IN_TITLE = Pattern.compile("\\b([A-Z][A-Z0-9]{1,9}-\\d{1,6})\\b");

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final GitQueries queries;
    private final PersonService people;
    private final ProjectService projects;
    private final GitProperties properties;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final LocalFetcher fetcher;
    private final GitScanner scanner = new GitScanner();

    ScanService(JdbcClient jdbc, JdbcTemplate template, GitQueries queries, PersonService people,
                ProjectService projects, GitProperties properties, ApplicationEventPublisher events,
                TransactionTemplate transactions, LocalFetcher fetcher) {
        this.jdbc = jdbc;
        this.template = template;
        this.queries = queries;
        this.people = people;
        this.projects = projects;
        this.properties = properties;
        this.events = events;
        this.transactions = transactions;
        this.fetcher = fetcher;
    }

    public BranchClassifier classifier() {
        return new BranchClassifier(properties.featureBranchPattern(), properties.mainBranches());
    }

    /** Scans one repository in its own transaction. A failure is kept on the repository, so the web page can show it. */
    public ScanReport scan(long repositoryId) {
        try {
            return transactions.execute(status -> doScan(repositoryId));
        } catch (NotFoundException e) {
            throw e;
        } catch (RuntimeException e) {
            // Inside a caller's transaction everything rolls back together, so there is nothing to record.
            if (!TransactionSynchronizationManager.isActualTransactionActive()) {
                jdbc.sql("update code_repository set last_scan_error = ? where id = ?")
                        .params(reason(e), repositoryId).update();
            }
            throw e;
        }
    }

    private static String reason(RuntimeException e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return message.length() > 500 ? message.substring(0, 500) : message;
    }

    private ScanReport doScan(long repositoryId) {
        long started = System.currentTimeMillis();
        CodeRepository repo = queries.repository(repositoryId);
        // Lock the repository row so concurrent scans of the same repository serialise.
        jdbc.sql("select id from code_repository where id = ? for update").param(repositoryId).query(Long.class).single();

        if (RepositoryService.isRemote(repo.location())) {
            GitScanner.cloneOrFetch(repo.location(), Path.of(repo.localPath()));
        } else if (properties.autoFetch()) {
            fetcher.fetch(Path.of(repo.localPath()));
        }

        BranchClassifier classifier = classifier();
        List<String> integration = repo.integrationBranches();
        List<String> preferred = new ArrayList<>(integration);
        preferred.addAll(properties.mainBranches());

        Set<String> known = new HashSet<>(jdbc.sql("select sha from git_commit where repository_id = ?")
                .param(repositoryId).query(String.class).list());

        GitScanner.Snapshot snap = scanner.scan(Path.of(repo.localPath()), known, preferred,
                name -> classifier.classify(name, integration).isShared());

        Map<String, String> previousIntegrationHeads = integrationHeads(repositoryId, integration);

        Map<String, Long> moduleIds = persistModules(repo, snap);
        int rules = persistCodeowners(repo, snap);
        persistCommits(repo, snap, moduleIds);
        int deleted = persistBranches(repo, snap, classifier);
        persistExclusiveCommits(repo, snap);
        int changes = persistIntegrationChanges(repo, snap, previousIntegrationHeads, moduleIds, classifier);

        jdbc.sql("update code_repository set last_scanned_at = now(), last_scan_error = null, default_branch = ?, updated_at = now() where id = ?")
                .params(snap.referenceBranch(), repositoryId).update();

        events.publishEvent(new RepositoryScanned(repo.projectId(), repositoryId, snap.newCommits().size()));
        ScanReport report = new ScanReport(repositoryId, repo.name(), snap.referenceBranch(), snap.branches().size(), deleted,
                snap.newCommits().size(), moduleIds.size(), rules, System.currentTimeMillis() - started, null);
        log.info("Scanned {}: {} ({} new integration changes)", repo.name(), report, changes);
        return report;
    }

    /** Scans every repository of a project. One that fails is reported with its error and does not stop the others. */
    public List<ScanReport> scanProject(String projectKey) {
        long projectId = projects.getByKey(projectKey).id();
        List<ScanReport> reports = new ArrayList<>();
        for (CodeRepository repo : queries.repositories(projectId)) {
            try {
                reports.add(scan(repo.id()));
            } catch (RuntimeException e) {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    throw e; // the caller's transaction is already marked for rollback
                }
                log.warn("Scan of {} failed: {}", repo.name(), e.getMessage(), e);
                reports.add(ScanReport.failed(repo, reason(e)));
            }
        }
        return reports;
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

    // ---------------------------------------------------------------- integration changes

    private Map<String, String> integrationHeads(long repositoryId, List<String> integration) {
        Map<String, String> heads = new HashMap<>();
        jdbc.sql("select name, head_sha from branch where repository_id = :repo and deleted = false and name in (:names)")
                .param("repo", repositoryId).param("names", integration)
                .query(rs -> {
                    heads.put(rs.getString("name"), rs.getString("head_sha"));
                });
        return heads;
    }

    /**
     * Records what landed on each integration branch since the last scan. A branch seen for the first time is only a
     * baseline: its history is not reported, so registering a repository never floods anyone with notifications.
     */
    private int persistIntegrationChanges(CodeRepository repo, GitScanner.Snapshot snap, Map<String, String> previous,
                                          Map<String, Long> moduleIds, BranchClassifier classifier) {
        int count = 0;
        for (GitScanner.ScannedBranch b : snap.branches()) {
            String old = previous.get(b.name());
            if (!repo.integrationBranches().contains(b.name()) || old == null || old.equals(b.headSha())) {
                continue;
            }
            List<GitScanner.IntegrationCommit> commits =
                    scanner.integrationCommits(Path.of(repo.localPath()), old, b.headSha(), MAX_CHANGES_PER_SCAN);
            if (commits.size() >= MAX_CHANGES_PER_SCAN) {
                log.warn("{} {}: {} or more new commits since the last scan; only the newest {} are analysed, older ones are skipped",
                        repo.name(), b.name(), MAX_CHANGES_PER_SCAN, MAX_CHANGES_PER_SCAN);
            }
            for (GitScanner.IntegrationCommit c : commits) {
                count += persistIntegrationChange(repo, b.name(), c, moduleIds, classifier) ? 1 : 0;
            }
        }
        return count;
    }

    private boolean persistIntegrationChange(CodeRepository repo, String branch, GitScanner.IntegrationCommit c,
                                             Map<String, Long> moduleIds, BranchClassifier classifier) {
        String title = c.message() == null ? "" : c.message().lines().findFirst().orElse("").trim();
        String mergedSha = c.parents().size() > 1 ? c.parents().get(1) : null;
        String sourceBranch = mergedBranch(repo.id(), title, mergedSha);
        String key = sourceBranch == null ? null : classifier.extractFeatureKey(sourceBranch).orElse(null);
        if (key == null) {
            Matcher m = KEY_IN_TITLE.matcher(title);
            key = m.find() ? m.group(1) : null;
        }
        Matcher revert = REVERTS.matcher(c.message() == null ? "" : c.message());
        String reverts = revert.find() ? revert.group(1) : null;
        Long authorId = c.authorEmail() == null || c.authorEmail().isBlank() ? null
                : people.resolveIdentity(repo.projectId(), c.authorEmail(), c.authorName());

        Optional<Long> id = jdbc.sql("""
                        insert into integration_change(project_id, repository_id, branch_name, sha, merged_sha, source_branch,
                            feature_key_hint, author_person_id, author_name, author_email, committed_at, title, fingerprint, reverts_sha)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (repository_id, branch_name, sha) do nothing returning id""")
                .params(repo.projectId(), repo.id(), branch, c.sha(), mergedSha, sourceBranch, key, authorId, c.authorName(),
                        c.authorEmail(), Timestamp.from(c.committedAt()), title.length() > 500 ? title.substring(0, 500) : title,
                        c.fingerprint(), reverts)
                .query(Long.class).optional();
        if (id.isEmpty()) {
            return false;
        }
        List<Object[]> rows = c.files().stream().map(f -> new Object[]{id.get(), f.path(),
                moduleIds.get(ModuleDetector.moduleFor(f.path(), moduleIds.keySet())), f.linesAdded(), f.linesDeleted()}).toList();
        template.batchUpdate("""
                insert into integration_change_file(change_id, path, module_id, lines_added, lines_deleted)
                values (?, ?, ?, ?, ?) on conflict do nothing""", rows);
        return true;
    }

    /** The branch a merge commit brought in: from the merge message, or the branch whose head is the merged commit. */
    private String mergedBranch(long repositoryId, String title, String mergedSha) {
        for (Pattern p : MERGED_BRANCH) {
            Matcher m = p.matcher(title);
            if (m.find()) {
                return m.group(1);
            }
        }
        if (mergedSha == null) {
            return null;
        }
        return jdbc.sql("select name from branch where repository_id = ? and head_sha = ? and kind = 'FEATURE' order by deleted, name limit 1")
                .params(repositoryId, mergedSha).query(String.class).optional().orElse(null);
    }
}
