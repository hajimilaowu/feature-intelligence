package io.featureintel.feature;

import io.featureintel.git.*;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Source;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScanAndFeatureLifecycleTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired GitQueries git;
    @Autowired FeatureService features;
    @Autowired BranchContextService contexts;
    @Autowired JdbcClient jdbc;

    @TempDir Path tmp;
    String projectKey;
    TestRepo repo;
    CodeRepository registered;

    @BeforeEach
    void setUp() throws Exception {
        projectKey = "p-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(projectKey, "Test", null);
        repo = TestRepo.init(tmp.resolve("svc"));
        repo.commit("alice", "cashflow/pom.xml", "<project/>", "init cashflow")
                .commit("bob", "ledger/pom.xml", "<project/>", "init ledger")
                .checkout("develop", true)
                .commit("alice", "cashflow/src/A.java", "a1", "cashflow work")
                .checkout("feature/FT-002-cashflow-rounding", true)
                .commit("carol", "cashflow/src/A.java", "rounding", "FT-002 rounding")
                .commit("carol", "ledger/src/L.java", "ledger hook", "FT-002 ledger hook")
                .checkout("develop", false);
        registered = repositories.register(projectKey, "svc", repo.dir().toString(), List.of("develop"));
    }

    private long commitCount() {
        return jdbc.sql("select count(*) from git_commit where repository_id = ?").param(registered.id()).query(Long.class).single();
    }

    @Test
    void scanIsIdempotent() {
        ScanReport first = scans.scan(registered.id());
        assertThat(first.newCommits()).isEqualTo(5);
        assertThat(first.referenceBranch()).isEqualTo("develop");
        ScanReport second = scans.scan(registered.id());
        assertThat(second.newCommits()).isZero();
        assertThat(commitCount()).isEqualTo(5);
        assertThat(git.branchesOfRepository(registered.id())).hasSize(3);
    }

    @Test
    void featureIsDiscoveredFromBranchWithModulesAndOwner() {
        scans.scan(registered.id());
        long projectId = projects.getByKey(projectKey).id();
        Feature f = features.get(projectId, "FT-002");
        assertThat(f.status()).isEqualTo(FeatureStatus.DRAFT);
        assertThat(f.confirmation()).isEqualTo(Confirmation.INFERRED);
        assertThat(f.name()).isEqualTo("cashflow rounding");

        FeatureDetail d = features.detail(f);
        assertThat(d.branches()).singleElement().satisfies(b -> {
            assertThat(b.branchName()).isEqualTo("feature/FT-002-cashflow-rounding");
            assertThat(b.exclusiveCommits()).isEqualTo(2);
            assertThat(b.source()).isEqualTo(Source.BRANCH_NAME);
        });
        assertThat(d.modules()).extracting(FeatureDetail.ModuleLink::path).containsExactlyInAnyOrder("cashflow", "ledger");
        assertThat(d.modules()).allSatisfy(m -> assertThat(m.evidence()).containsEntry("commits", 1));
        assertThat(f.ownerSource()).isEqualTo(Source.COMMIT_HISTORY);
        assertThat(f.ownerConfirmation()).isEqualTo(Confirmation.INFERRED);
    }

    @Test
    void humanAdoptsDraftAndRejectedLinksStayRejected() {
        scans.scan(registered.id());
        Feature adopted = features.create(projectKey, new FeatureService.CreateFeature("ft-002", "现金流", "desc", null, null, null));
        assertThat(adopted.confirmation()).isEqualTo(Confirmation.CONFIRMED);
        assertThat(adopted.status()).isEqualTo(FeatureStatus.ACTIVE);

        FeatureDetail d = features.detail(projectKey, "FT-002");
        long ledgerLink = d.modules().stream().filter(m -> m.path().equals("ledger")).findFirst().orElseThrow().id();
        features.unlinkModule(projectKey, "FT-002", ledgerLink);
        scans.scan(registered.id());
        assertThat(features.detail(projectKey, "FT-002").modules())
                .filteredOn(m -> m.path().equals("ledger"))
                .singleElement().extracting(FeatureDetail.ModuleLink::confirmation).isEqualTo(Confirmation.REJECTED);
    }

    @Test
    void mergeIntoIntegrationMovesWorkToSharedStage() throws Exception {
        scans.scan(registered.id());
        BranchContext personal = contexts.resolve(projectKey, "svc", "feature/FT-002-cashflow-rounding");
        assertThat(personal.stage()).isEqualTo(BranchContext.Stage.PERSONAL);
        assertThat(personal.feature().feature().key()).isEqualTo("FT-002");

        repo.merge("feature/FT-002-cashflow-rounding", "develop");
        scans.scan(registered.id());
        Branch branch = git.findBranch(registered.id(), "feature/FT-002-cashflow-rounding").orElseThrow();
        assertThat(branch.exclusiveCommits()).isZero();
        // History of what the feature touched is kept after the merge.
        assertThat(features.detail(projectKey, "FT-002").modules()).hasSize(2);

        BranchContext shared = contexts.resolve(projectKey, repo.dir().toString(), "develop");
        assertThat(shared.stage()).isEqualTo(BranchContext.Stage.SHARED);
        assertThat(shared.featureKey()).isNull();
    }

    @Test
    void newCommitsAreIncrementalAndDeletedBranchesAreMarked() throws Exception {
        scans.scan(registered.id());
        repo.checkout("feature/FT-002-cashflow-rounding", false).commit("carol", "cashflow/src/A.java", "more", "more");
        assertThat(scans.scan(registered.id()).newCommits()).isEqualTo(1);
        assertThat(git.findBranch(registered.id(), "feature/FT-002-cashflow-rounding").orElseThrow().exclusiveCommits()).isEqualTo(3);

        repo.checkout("develop", false).deleteBranch("feature/FT-002-cashflow-rounding");
        ScanReport report = scans.scan(registered.id());
        assertThat(report.deletedBranches()).isEqualTo(1);
        assertThat(git.findBranch(registered.id(), "feature/FT-002-cashflow-rounding").orElseThrow().deleted()).isTrue();
    }

    @Test
    void unscannedBranchStillResolvesFeatureKey() {
        BranchContext ctx = contexts.resolve(projectKey, "svc", "feature/FT-777-new-idea");
        assertThat(ctx.scanned()).isFalse();
        assertThat(ctx.featureKey()).isEqualTo("FT-777");
        assertThat(ctx.feature()).isNull();
    }

    @Test
    void manualOwnerIsNotOverwrittenByInference() {
        scans.scan(registered.id());
        long projectId = projects.getByKey(projectKey).id();
        long alice = jdbc.sql("select person_id from person_identity where project_id = ? and email = 'alice@test.local'")
                .param(projectId).query(Long.class).single();
        features.assignOwner(projectKey, "FT-002", alice);
        scans.scan(registered.id());
        Feature f = features.get(projectId, "FT-002");
        assertThat(f.ownerPersonId()).isEqualTo(alice);
        assertThat(f.ownerSource()).isEqualTo(Source.MANUAL);
    }

    @Test
    void validation() {
        assertThatThrownBy(() -> features.create(projectKey, new FeatureService.CreateFeature("bad key", "x", null, null, null, null)))
                .hasMessageContaining("FT-001");
        assertThatThrownBy(() -> repositories.register(projectKey, "nope", tmp.resolve("missing").toString(), null))
                .hasMessageContaining("Not a git repository");
        features.create(projectKey, new FeatureService.CreateFeature("FT-1", "A", null, null, null, null));
        assertThatThrownBy(() -> features.addDependency(projectKey, "FT-1", "FT-1", null)).hasMessageContaining("itself");
    }
}
