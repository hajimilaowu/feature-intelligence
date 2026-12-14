package io.featureintel.git;

import io.featureintel.demo.DemoRepositoryGenerator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class GitScannerTest {

    @TempDir
    static Path dir;
    static Map<String, Path> repos;

    @BeforeAll
    static void generate() {
        repos = new DemoRepositoryGenerator(42L, Instant.parse("2026-12-01T00:00:00Z")).generate(dir);
    }

    private GitScanner.Snapshot scan(String repo, Set<String> known) {
        BranchClassifier c = BranchClassifier.defaults();
        return new GitScanner().scan(repos.get(repo), known, List.of("develop", "main", "master"),
                name -> c.classify(name, List.of("develop")).isShared());
    }

    @Test
    void readsBranchesModulesAndCodeowners() {
        GitScanner.Snapshot snap = scan("trade-core", Set.of());
        assertThat(snap.referenceBranch()).isEqualTo("develop");
        assertThat(snap.branches()).extracting(GitScanner.ScannedBranch::name).contains(
                "main", "develop", "release/2026.11", "feature/FT-001-swap-trade-v2", "feature/FT-003-ledger-reconciliation");
        assertThat(snap.codeownersFile()).isEqualTo(".github/CODEOWNERS");
        assertThat(ModuleDetector.detect(snap.files(), snap.rootPom())).extracting(ModuleDetector.DetectedModule::path)
                .containsExactly("swap-trade", "trade-ledger", "lending", ".");
    }

    @Test
    void featureBranchIsolation_onlyUnsharedCommitsAreExclusive() {
        GitScanner.Snapshot snap = scan("trade-core", Set.of());
        assertThat(snap.exclusiveCommitsByBranch().get("feature/FT-001-swap-trade-v2")).hasSize(4);
        assertThat(snap.exclusiveCommitsByBranch().get("feature/FT-004-lending-rollover")).hasSize(2);
        // Merged into develop: the work is shared, nothing is exclusive any more.
        assertThat(snap.exclusiveCommitsByBranch().get("feature/FT-003-ledger-reconciliation")).isEmpty();
        // Shared branches are never reported as exclusive.
        assertThat(snap.exclusiveCommitsByBranch()).doesNotContainKeys("develop", "main", "release/2026.11");
    }

    @Test
    void parsesReviewTrailersAndFileStats() {
        GitScanner.Snapshot snap = scan("platform", Set.of());
        assertThat(snap.newCommits()).anySatisfy(c -> assertThat(c.reviewerEmails()).isNotEmpty());
        GitScanner.ScannedCommit first = snap.newCommits().getFirst();
        assertThat(first.parentCount()).isZero();
        assertThat(first.files()).isNotEmpty();
        assertThat(first.linesAdded()).isPositive();
    }

    @Test
    void knownCommitsAreSkipped() {
        GitScanner.Snapshot first = scan("treasury", Set.of());
        Set<String> known = first.newCommits().stream().map(GitScanner.ScannedCommit::sha).collect(Collectors.toCollection(HashSet::new));
        assertThat(scan("treasury", known).newCommits()).isEmpty();
    }

    @Test
    void integrationCommitsAreOldestFirstCappedAtTheNewestAndEmptyWhenTheOldHeadIsGone() {
        Path repo = repos.get("treasury");
        String head = scan("treasury", Set.of()).branches().stream()
                .filter(b -> b.name().equals("develop")).findFirst().orElseThrow().headSha();
        GitScanner scanner = new GitScanner();
        String root = scan("treasury", Set.of()).newCommits().getFirst().sha();

        List<GitScanner.IntegrationCommit> all = scanner.integrationCommits(repo, root, head, 1000);
        assertThat(all).isNotEmpty();
        assertThat(all.getLast().sha()).isEqualTo(head);

        List<GitScanner.IntegrationCommit> capped = scanner.integrationCommits(repo, root, head, 2);
        assertThat(capped).extracting(GitScanner.IntegrationCommit::sha)
                .containsExactlyElementsOf(all.subList(all.size() - 2, all.size()).stream().map(GitScanner.IntegrationCommit::sha).toList());

        // A previous head that no longer exists (history rewritten and collected) starts a new baseline.
        assertThat(scanner.integrationCommits(repo, "0123456789abcdef0123456789abcdef01234567", head, 10)).isEmpty();
    }

    @Test
    void reviewerTrailerParsing() {
        assertThat(GitScanner.reviewers("Fix x\n\nReviewed-by: Sun Hao <Sun.Hao@demo.local>\nReviewed-by: A <a@x.io>"))
                .containsExactly("sun.hao@demo.local", "a@x.io");
        assertThat(GitScanner.reviewers("no trailers")).isEmpty();
    }
}
