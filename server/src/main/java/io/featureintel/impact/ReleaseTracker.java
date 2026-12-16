package io.featureintel.impact;

import io.featureintel.git.Branch;
import io.featureintel.git.BranchKind;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.GitReader;
import io.featureintel.git.RepositoryScanned;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Marks changes that were merged into an integration branch as released once main/master or a release branch contains
 * them, so a feature's stage moves to "released" by itself. Runs after the impact analysis of each scan.
 */
@Service
class ReleaseTracker {

    private static final Logger log = LoggerFactory.getLogger(ReleaseTracker.class);
    private static final int MAX_PER_SCAN = 500;

    private record Pending(long id, String sha, String branch) {
    }

    private final JdbcClient jdbc;
    private final GitQueries git;
    private final GitReader reader;

    ReleaseTracker(JdbcClient jdbc, GitQueries git, GitReader reader) {
        this.jdbc = jdbc;
        this.git = git;
        this.reader = reader;
    }

    @EventListener
    @Order(110)
    void on(RepositoryScanned event) {
        try {
            track(event.repositoryId());
        } catch (RuntimeException e) {
            // Release tracking is a nicety; it must never fail a scan.
            log.warn("Could not check releases of repository {}: {}", event.repositoryId(), e.toString());
        }
    }

    int track(long repositoryId) {
        List<Branch> released = git.branchesOfRepository(repositoryId).stream()
                .filter(b -> !b.deleted() && (b.kind() == BranchKind.MAIN || b.kind() == BranchKind.RELEASE))
                .sorted(Comparator.comparing((Branch b) -> b.kind() != BranchKind.MAIN).thenComparing(Branch::name))
                .toList();
        if (released.isEmpty()) {
            return 0;
        }
        Set<String> releaseNames = new HashSet<>();
        released.forEach(b -> releaseNames.add(b.name()));
        List<Pending> pending = jdbc.sql("""
                        select id, sha, branch_name from integration_change
                        where repository_id = ? and released_at is null
                        order by committed_at desc limit ?""")
                .params(repositoryId, MAX_PER_SCAN)
                .query((rs, i) -> new Pending(rs.getLong("id"), rs.getString("sha"), rs.getString("branch_name")))
                .list();
        int marked = 0;
        // A change recorded on a release branch itself (when it is configured as an integration branch) is released.
        for (Pending p : pending) {
            if (releaseNames.contains(p.branch())) {
                marked += mark(p.id(), p.branch());
            }
        }
        List<Pending> rest = pending.stream().filter(p -> !releaseNames.contains(p.branch())).toList();
        if (rest.isEmpty()) {
            return marked;
        }
        Map<String, String> heads = new LinkedHashMap<>();
        released.forEach(b -> heads.put(b.name(), b.headSha()));
        CodeRepository repo = git.repository(repositoryId);
        Map<String, String> containing = reader.containingBranch(repo, rest.stream().map(Pending::sha).toList(), heads);
        for (Pending p : rest) {
            String branch = containing.get(p.sha());
            if (branch != null) {
                marked += mark(p.id(), branch);
            }
        }
        return marked;
    }

    private int mark(long changeId, String branch) {
        return jdbc.sql("update integration_change set released_at = now(), released_branch = ? where id = ? and released_at is null")
                .params(branch, changeId).update();
    }
}
