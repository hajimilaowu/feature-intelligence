package io.featureintel.impact;

import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImpactFlowTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired FeatureService features;
    @Autowired PersonService people;
    @Autowired NotificationService notifications;
    @Autowired ChangeQueries changes;
    @Autowired CiStatusService ci;

    @TempDir Path tmp;
    String projectKey;
    long projectId;
    TestRepo repo;
    CodeRepository registered;

    /**
     * cashflow is alice's module and ledger is bob's. carol works on FT-002 (cashflow), erin on FT-011 (cashflow too),
     * and dave owns FT-010, which depends on FT-002.
     */
    @BeforeEach
    void setUp() throws Exception {
        projectKey = "p-" + UUID.randomUUID().toString().substring(0, 8);
        projectId = projects.create(projectKey, "Test", null).id();
        repo = TestRepo.init(tmp.resolve("svc"));
        repo.commit("alice", "cashflow/pom.xml", "<project/>", "init cashflow")
                .commit("bob", "ledger/pom.xml", "<project/>", "init ledger")
                .checkout("develop", true)
                .commit("alice", "cashflow/src/A.java", "a1", "cashflow work")
                .commit("alice", "cashflow/src/A.java", "a2", "more cashflow work")
                .commit("bob", "ledger/src/L.java", "l1", "ledger work")
                .checkout("release", true)
                .checkout("feature/FT-002-cashflow-rounding", true)
                .commit("carol", "cashflow/src/A.java", "rounding", "FT-002 rounding")
                .checkout("develop", false)
                .checkout("feature/FT-011-cashflow-netting", true)
                .commit("erin", "cashflow/src/N.java", "netting", "FT-011 netting")
                .checkout("develop", false);
        registered = repositories.register(projectKey, "svc", repo.dir().toString(), List.of("develop", "release"));
        scans.scan(registered.id());
        long dave = people.resolveIdentity(projectId, "dave@test.local", "dave");
        features.create(projectKey, new FeatureService.CreateFeature("FT-010", "accounting", null, null, dave, FeatureStatus.ACTIVE));
        features.addDependency(projectKey, "FT-010", "FT-002", null);
    }

    @AfterEach
    void tearDown() {
        repo.close();
    }

    private long person(String name) {
        return people.resolveIdentity(projectId, name + "@test.local", name);
    }

    private Map<String, List<String>> reasonsBySha(String sha) {
        return notifications.list(projectId, null, null, 100).stream()
                .filter(n -> n.change().sha().equals(sha))
                .collect(Collectors.toMap(n -> n.recipient().name(),
                        n -> n.reasons().stream().map(ImpactReason::kind).sorted().toList()));
    }

    private Views.NotificationView notification(String sha, String recipient) {
        return notifications.list(projectId, person(recipient), null, 100).stream()
                .filter(n -> n.change().sha().equals(sha)).findFirst().orElseThrow();
    }

    @Test
    void firstScanIsOnlyABaselineAndPersonalBranchesNotifyNobody() throws Exception {
        assertThat(changes.recent(projectId, 50)).isEmpty();

        repo.checkout("feature/FT-002-cashflow-rounding", false)
                .commit("carol", "cashflow/src/A.java", "rounding 2", "FT-002 more rounding")
                .checkout("develop", false);
        scans.scan(registered.id());

        assertThat(changes.recent(projectId, 50)).isEmpty();
        assertThat(notifications.list(projectId, null, null, 100)).isEmpty();
    }

    @Test
    void mergeIntoDevelopNotifiesOwnerDependentsAndOverlappingBranchesButNotTheAuthor() throws Exception {
        repo.merge("feature/FT-002-cashflow-rounding", "develop");
        String merge = repo.head("develop");
        scans.scan(registered.id());

        Views.ChangeView change = changes.recent(projectId, 10).getFirst();
        assertThat(change.kind()).isEqualTo("MERGE");
        assertThat(change.sha()).isEqualTo(merge);
        assertThat(change.featureKey()).isEqualTo("FT-002");
        assertThat(change.sourceBranch()).isEqualTo("feature/FT-002-cashflow-rounding");
        assertThat(change.modules()).containsExactly("cashflow");
        assertThat(change.ci().state()).isEqualTo(CiState.UNKNOWN);

        Map<String, List<String>> reasons = reasonsBySha(merge);
        assertThat(reasons.get("carol")).contains("OWNS_CHANGED_FEATURE");
        assertThat(reasons.get("dave")).containsExactly("DEPENDS_ON_CHANGED_FEATURE");
        assertThat(reasons.get("erin")).contains("BRANCH_OVERLAP");
        assertThat(reasons.get("alice")).contains("MODULE_MAINTAINER");
        assertThat(reasons).doesNotContainKey("Lead"); // the merge author
        assertThat(reasons).doesNotContainKey("bob"); // ledger was not touched

        Views.NotificationView forErin = notification(merge, "erin");
        assertThat(forErin.status()).isEqualTo(NotificationStatus.PENDING);
        assertThat(forErin.reasons()).filteredOn(r -> r.kind().equals("BRANCH_OVERLAP")).singleElement()
                .satisfies(r -> assertThat(r.branch()).isEqualTo("feature/FT-011-cashflow-netting"));

        // Scanning again changes nothing.
        scans.scan(registered.id());
        assertThat(changes.recent(projectId, 10)).hasSize(1);
        assertThat(notifications.list(projectId, null, null, 100)).hasSize(reasons.size());
    }

    @Test
    void filesOutsideEveryModuleNotifyNobodyWhenTheRepositoryHasModules() throws Exception {
        repo.commit("frank", "README.md", "docs 1", "readme")
                .commit("frank", "README.md", "docs 2", "readme again")
                .checkout("feature/FT-020-docs", true)
                .commit("gina", "README.md", "gina docs", "FT-020 docs")
                .checkout("develop", false);
        scans.scan(registered.id());

        repo.commit("hank", "README.md", "docs 3", "readme fix");
        String sha = repo.head("develop");
        scans.scan(registered.id());

        assertThat(reasonsBySha(sha)).isEmpty();
    }

    @Test
    void directCommitByTheMaintainerDoesNotNotifyThemselves() throws Exception {
        repo.commit("alice", "cashflow/src/A.java", "a3", "cashflow fix");
        String sha = repo.head("develop");
        scans.scan(registered.id());

        Map<String, List<String>> reasons = reasonsBySha(sha);
        assertThat(reasons).doesNotContainKey("alice");
        // Both have unmerged work on cashflow, and their features (found from their branches) use cashflow too.
        assertThat(reasons.get("erin")).containsExactly("BRANCH_OVERLAP", "SHARES_MODULE");
        assertThat(reasons.get("carol")).containsExactly("BRANCH_OVERLAP", "SHARES_MODULE");
    }

    @Test
    void sameContentOnASecondIntegrationBranchIsADuplicateAndNotifiesNobodyAgain() throws Exception {
        repo.commit("bob", "cashflow/src/A.java", "hotfix", "cashflow hotfix");
        String original = repo.head("develop");
        repo.checkout("release", false).cherryPick(original).checkout("develop", false);
        String picked = repo.head("release");
        scans.scan(registered.id());

        Map<String, Views.ChangeView> bySha = changes.recent(projectId, 10).stream()
                .collect(Collectors.toMap(Views.ChangeView::sha, c -> c));
        assertThat(bySha.get(original).kind()).isEqualTo("MERGE");
        assertThat(bySha.get(picked).kind()).isEqualTo("DUPLICATE");
        assertThat(bySha.get(picked).duplicateOfEventId()).isEqualTo(bySha.get(original).eventId());
        assertThat(reasonsBySha(picked)).isEmpty();
        assertThat(reasonsBySha(original)).isNotEmpty();
    }

    @Test
    void revertClosesOpenNotificationsAndTellsPeopleWhoAlreadyHandledTheChange() throws Exception {
        repo.commit("bob", "cashflow/src/A.java", "risky", "cashflow risky change");
        String risky = repo.head("develop");
        scans.scan(registered.id());

        Views.NotificationView alice = notification(risky, "alice");
        notifications.transition(alice.id(), NotificationStatus.RESOLVED, "adjusted the cashflow job", person("alice"), alice.version());
        Views.NotificationView erin = notification(risky, "erin");
        notifications.transition(erin.id(), NotificationStatus.IN_PROGRESS, null, person("erin"), null);

        repo.revert("bob", risky);
        String revert = repo.head("develop");
        scans.scan(registered.id());

        Map<String, Views.ChangeView> bySha = changes.recent(projectId, 10).stream()
                .collect(Collectors.toMap(Views.ChangeView::sha, c -> c));
        assertThat(bySha.get(risky).status()).isEqualTo("REVERTED");
        assertThat(bySha.get(revert).kind()).isEqualTo("REVERT");
        assertThat(bySha.get(revert).revertsEventId()).isEqualTo(bySha.get(risky).eventId());

        Views.NotificationView erinAfter = notifications.get(erin.id());
        assertThat(erinAfter.status()).isEqualTo(NotificationStatus.RESOLVED);
        assertThat(erinAfter.note()).contains("已被回滚");
        assertThat(notifications.history(erin.id())).last().satisfies(t -> {
            assertThat(t.actor()).isEqualTo("SYSTEM");
            assertThat(t.from()).isEqualTo(NotificationStatus.IN_PROGRESS);
        });
        assertThat(notifications.get(alice.id()).status()).isEqualTo(NotificationStatus.RESOLVED);
        assertThat(reasonsBySha(revert)).containsOnlyKeys("alice")
                .containsEntry("alice", List.of("HANDLED_CHANGE_REVERTED"));

        // Re-applying the change after its revert is a new change, not a duplicate.
        repo.revert("bob", revert);
        String reapplied = repo.head("develop");
        scans.scan(registered.id());
        Views.ChangeView again = changes.recent(projectId, 10).stream().filter(c -> c.sha().equals(reapplied)).findFirst().orElseThrow();
        assertThat(again.kind()).isEqualTo("MERGE");
        assertThat(reasonsBySha(reapplied)).isNotEmpty();
    }

    @Test
    void revertTellsTheAuthorOfTheRevertedChange() throws Exception {
        repo.commit("erin", "cashflow/src/B.java", "b", "cashflow tweak by erin");
        String tweak = repo.head("develop");
        scans.scan(registered.id());
        assertThat(reasonsBySha(tweak)).doesNotContainKey("erin");

        repo.revert("bob", tweak);
        String revert = repo.head("develop");
        scans.scan(registered.id());
        assertThat(reasonsBySha(revert)).containsEntry("erin", List.of("YOUR_CHANGE_REVERTED"));
        Views.NotificationView told = notification(revert, "erin");
        assertThat(told.reasons().getFirst().detail()).contains("cashflow tweak by erin").contains("bob");
        assertThat(told.status()).isEqualTo(NotificationStatus.PENDING);
    }

    @Test
    void notificationTransitionsAreValidatedAndKeptAsHistory() throws Exception {
        repo.commit("bob", "cashflow/src/A.java", "change", "cashflow change");
        String sha = repo.head("develop");
        scans.scan(registered.id());
        Views.NotificationView n = notification(sha, "alice");
        long alice = person("alice");

        assertThatThrownBy(() -> notifications.transition(n.id(), NotificationStatus.IGNORED, "  ", alice, null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> notifications.transition(n.id(), NotificationStatus.PENDING, null, alice, null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> notifications.transition(n.id(), NotificationStatus.IN_PROGRESS, null, alice, n.version() + 5))
                .isInstanceOf(OptimisticLockingFailureException.class);

        Views.NotificationView ignored = notifications.transition(n.id(), NotificationStatus.IGNORED, "only touches tests", alice, n.version());
        assertThat(ignored.status()).isEqualTo(NotificationStatus.IGNORED);
        assertThat(ignored.note()).isEqualTo("only touches tests");
        assertThatThrownBy(() -> notifications.transition(n.id(), NotificationStatus.RESOLVED, null, alice, null))
                .isInstanceOf(BadRequestException.class);
        Views.NotificationView reopened = notifications.transition(n.id(), NotificationStatus.PENDING, null, alice, null);
        assertThat(reopened.status()).isEqualTo(NotificationStatus.PENDING);

        assertThat(notifications.history(n.id())).extracting(Views.Transition::to)
                .containsExactly(NotificationStatus.PENDING, NotificationStatus.IGNORED, NotificationStatus.PENDING);
        assertThat(notifications.history(n.id()).get(1).actorPerson().name()).isEqualTo("alice");
        assertThat(notifications.list(projectId, alice, NotificationStatus.IGNORED, 10)).isEmpty();
    }

    @Test
    void ciReportsAreShownOnChanges() throws Exception {
        repo.commit("bob", "ledger/src/L.java", "l2", "ledger change");
        String sha = repo.head("develop");
        scans.scan(registered.id());

        ci.record(registered.id(), sha.substring(0, 10), "build", "success", "https://ci.example/1");
        ci.record(registered.id(), sha, "lint", "running", null);
        Views.ChangeView change = changes.recent(projectId, 1).getFirst();
        assertThat(change.ci().state()).isEqualTo(CiState.PENDING);
        assertThat(change.ci().checks()).extracting(Views.CiCheck::name).containsExactly("build", "lint");

        ci.record(registered.id(), sha, "lint", "failed", null);
        assertThat(changes.recent(projectId, 1).getFirst().ci().state()).isEqualTo(CiState.FAILURE);
        ci.record(registered.id(), sha, "lint", "passed", null);
        assertThat(changes.recent(projectId, 1).getFirst().ci().state()).isEqualTo(CiState.SUCCESS);
        assertThatThrownBy(() -> ci.record(registered.id(), "not-a-sha", "build", "success", null))
                .isInstanceOf(BadRequestException.class);
    }
}
