package io.featureintel.harness;

import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.impact.ImpactReason;
import io.featureintel.impact.NotificationService;
import io.featureintel.impact.Views;
import io.featureintel.people.PersonService;
import io.featureintel.progress.ProgressService;
import io.featureintel.progress.RequirementChange;
import io.featureintel.progress.RequirementService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.ForbiddenException;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The AI tool writes down progress and requirement changes; they come back in the next session and reach dependents. */
class ProgressAndRequirementTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired FeatureService features;
    @Autowired PersonService people;
    @Autowired NotificationService notifications;
    @Autowired ProgressService progress;
    @Autowired RequirementService requirements;
    @Autowired HarnessService harness;

    @TempDir Path tmp;
    String projectKey;
    long projectId;
    TestRepo repo;
    CodeRepository registered;
    HookRequest.Repo carolsClone;

    /** carol works on FT-002; dave owns FT-010, which depends on FT-002. */
    @BeforeEach
    void setUp() throws Exception {
        projectKey = "g-" + UUID.randomUUID().toString().substring(0, 8);
        projectId = projects.create(projectKey, "Progress", null).id();
        repo = TestRepo.init(tmp.resolve("svc"));
        repo.commit("alice", "cashflow/pom.xml", "<project/>", "init cashflow")
                .checkout("develop", true)
                .commit("alice", "cashflow/src/A.java", "a1", "cashflow work")
                .checkout("feature/FT-002-cashflow-rounding", true)
                .commit("carol", "cashflow/src/A.java", "rounding", "FT-002 rounding")
                .checkout("develop", false);
        registered = repositories.register(projectKey, "svc", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());
        long dave = people.resolveIdentity(projectId, "dave@test.local", "dave");
        features.create(projectKey, new FeatureService.CreateFeature("FT-010", "accounting", null, null, dave, FeatureStatus.ACTIVE));
        features.addDependency(projectKey, "FT-010", "FT-002", null);
        carolsClone = new HookRequest.Repo(repo.dir().toString(), null, "feature/FT-002-cashflow-rounding", null);
    }

    @AfterEach
    void tearDown() {
        repo.close();
    }

    HarnessService.NoteRequest note(HookRequest.Repo clone, String email, String featureKey, String summary) {
        return new HarnessService.NoteRequest(null, clone, email, "mcp", featureKey, summary, "补分页", "等 fx-quote 的新字段",
                "取整用 HALF_EVEN", "客户要求", "产品 王芳", null);
    }

    String start(HookRequest.Repo clone, String email) {
        return harness.handle(new HookRequest("codex", "SessionStart", "s-" + UUID.randomUUID(), null, clone, email,
                "m", "startup", null, null, null)).context();
    }

    long person(String name) {
        return people.byEmail(projectId, name + "@test.local").orElseThrow().id();
    }

    @Test
    void progressIsKeptOnTheFeatureAndHandedToTheNextSession() {
        HarnessService.NoteAnswer answer = harness.recordProgress(note(carolsClone, "carol@test.local", null, "取整逻辑完成"));
        assertThat(answer.featureKey()).isEqualTo("FT-002");
        assertThat(answer.text()).contains("FT-002");

        long ft002 = features.get(projectId, "FT-002").id();
        assertThat(progress.ofFeature(ft002, 10)).singleElement().satisfies(e -> {
            assertThat(e.personId()).isEqualTo(person("carol"));
            assertThat(e.branch()).isEqualTo("feature/FT-002-cashflow-rounding");
            assertThat(e.nextSteps()).isEqualTo("补分页");
            assertThat(e.decisions()).isEqualTo("取整用 HALF_EVEN");
        });
        // Another tool, the next day: it continues where the last one stopped.
        assertThat(start(carolsClone, "carol@test.local"))
                .contains("最近的开发进度")
                .contains("取整逻辑完成")
                .contains("下一步：补分页")
                .contains("record_progress")
                .hasSizeLessThanOrEqualTo(ContextRenderer.MAX_CHARS);

        assertThatThrownBy(() -> harness.recordProgress(note(carolsClone, "carol@test.local", null, "  ")))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void progressOnABranchTheServerDoesNotKnowYetIsLinkedByTheNextScan() throws Exception {
        String branch = "feature/FT-030-fees";
        HookRequest.Repo newClone = new HookRequest.Repo(repo.dir().toString(), null, branch, null);
        harness.recordProgress(note(newClone, "Frank@Test.local", null, "费用计算骨架"));

        repo.checkout(branch, true).commit("frank", "cashflow/src/F.java", "fees", "FT-030 fees").checkout("develop", false);
        scans.scan(registered.id());

        long ft030 = features.get(projectId, "FT-030").id();
        assertThat(progress.ofFeature(ft030, 10)).singleElement().satisfies(e -> {
            assertThat(e.summary()).isEqualTo("费用计算骨架");
            assertThat(e.personId()).isEqualTo(person("frank"));
        });
    }

    @Test
    void requirementChangeIsRecordedMovesTheVersionAndTellsDependentsButNotTheRecorder() {
        HarnessService.NoteRequest req = new HarnessService.NoteRequest(null, carolsClone, "carol@test.local", "mcp", null,
                "对账单增加币种筛选", null, null, null, "客户要求", "产品 王芳", "v1.2");
        HarnessService.NoteAnswer answer = harness.recordRequirementChange(req);
        assertThat(answer.text()).contains("FT-002").contains("v1.2").contains("已通知 1 位");

        assertThat(features.get(projectId, "FT-002").requirementVersion()).isEqualTo("v1.2");
        RequirementChange change = requirements.get(answer.id());
        assertThat(change.source()).isEqualTo("HARNESS");
        assertThat(change.recordedByPersonId()).isEqualTo(person("carol"));

        List<Views.NotificationView> forDave = notifications.open(projectId, person("dave"), 10);
        assertThat(forDave).singleElement().satisfies(n -> {
            assertThat(n.change()).isNull();
            assertThat(n.requirement().id()).isEqualTo(change.id());
            assertThat(n.reasons()).extracting(ImpactReason::kind).containsExactly("DEPENDS_ON_CHANGED_REQUIREMENT");
            assertThat(n.reasons().getFirst().featureKey()).isEqualTo("FT-010");
        });
        assertThat(notifications.open(projectId, person("carol"), 10)).isEmpty();
        assertThat(harness.impacts(null, carolsClone, "dave@test.local").text()).contains("FT-002").contains("需求变了")
                .contains("对账单增加币种筛选");

        assertThat(start(carolsClone, "carol@test.local")).contains("最近记录的需求变更").contains("对账单增加币种筛选");
        assertThat(start(carolsClone, "dave@test.local")).contains("需要你跟进的上游变更");

        // Retracting: only the recorder or the owner, and always with a reason.
        assertThatThrownBy(() -> requirements.retract(change.id(), "wrong", person("dave")))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> requirements.retract(change.id(), " ", person("carol")))
                .isInstanceOf(BadRequestException.class);
        assertThat(requirements.retract(change.id(), "记错了 Feature", person("carol")).status()).isEqualTo("RETRACTED");
        assertThat(start(carolsClone, "carol@test.local")).doesNotContain("对账单增加币种筛选");
    }

    @Test
    void requirementChangeNeedsAFeature() {
        HookRequest.Repo develop = new HookRequest.Repo(repo.dir().toString(), null, "develop", null);
        assertThatThrownBy(() -> harness.recordRequirementChange(note(develop, "carol@test.local", null, "x")))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("featureKey");
        assertThat(harness.recordRequirementChange(note(develop, "carol@test.local", "ft-010", "改口径")).featureKey())
                .isEqualTo("FT-010");
        // dave owns FT-010 and someone else recorded it, so he is told.
        assertThat(notifications.open(projectId, person("dave"), 10)).singleElement()
                .satisfies(n -> assertThat(n.reasons().getFirst().kind()).isEqualTo("OWNS_FEATURE_REQUIREMENT_CHANGED"));
    }
}
