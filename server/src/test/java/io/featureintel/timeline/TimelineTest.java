package io.featureintel.timeline;

import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.people.PersonService;
import io.featureintel.progress.ProgressService;
import io.featureintel.progress.RequirementService;
import io.featureintel.project.ProjectService;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TimelineTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired FeatureService features;
    @Autowired PersonService people;
    @Autowired ProgressService progress;
    @Autowired RequirementService requirements;
    @Autowired TimelineService timelines;

    @TempDir Path tmp;
    String projectKey;
    long projectId;
    TestRepo repo;
    CodeRepository registered;

    @BeforeEach
    void setUp() throws Exception {
        projectKey = "t-" + UUID.randomUUID().toString().substring(0, 8);
        projectId = projects.create(projectKey, "Timeline", null).id();
        repo = TestRepo.init(tmp.resolve("svc"));
        repo.commit("alice", "cashflow/pom.xml", "<project/>", "init cashflow")
                .checkout("develop", true)
                .commit("alice", "cashflow/src/A.java", "a1", "cashflow work")
                .checkout("feature/FT-002-cashflow-rounding", true)
                .commit("carol", "cashflow/src/A.java", "rounding", "FT-002 rounding")
                .commit("carol", "cashflow/src/A.java", "rounding 2", "FT-002 rounding for fx")
                .checkout("develop", false)
                .checkout("feature/FT-011-cashflow-netting", true)
                .commit("erin", "cashflow/src/N.java", "netting", "FT-011 netting")
                .checkout("develop", false);
        registered = repositories.register(projectKey, "svc", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());
        long dave = people.resolveIdentity(projectId, "dave@test.local", "dave");
        features.create(projectKey, new FeatureService.CreateFeature("FT-010", "accounting", null, null, dave, FeatureStatus.ACTIVE));
    }

    @AfterEach
    void tearDown() {
        repo.close();
    }

    @Test
    void stageFollowsTheWorkWithoutAnyoneUpdatingIt() throws Exception {
        Map<String, Timeline.Stage> before = timelines.stages(projectKey);
        assertThat(before.get("FT-010").code()).isEqualTo("NOT_STARTED");
        assertThat(before.get("FT-002").code()).isEqualTo("IN_DEVELOPMENT");
        assertThat(before.get("FT-002").detail()).contains("2 个提交");

        long ft002 = features.get(projectId, "FT-002").id();
        long carol = people.byEmail(projectId, "carol@test.local").orElseThrow().id();
        progress.record(new ProgressService.Origin(projectId, ft002, carol, registered.id(), "feature/FT-002-cashflow-rounding",
                "carol@test.local", "mcp"), new ProgressService.NewEntry("取整完成", "补测试", "等 dave 确认口径", null));
        requirements.record(projectKey, "FT-002", new RequirementService.NewChange("取整改为 HALF_EVEN", "监管要求",
                "产品 王芳", "v2"), carol, "MANUAL", null);

        repo.merge("feature/FT-002-cashflow-rounding", "develop");
        scans.scan(registered.id());

        Timeline t = timelines.timeline(projectKey, "FT-002");
        assertThat(t.stage().code()).isEqualTo("INTEGRATED");
        assertThat(t.stage().blockers()).isEqualTo("等 dave 确认口径");
        assertThat(t.events()).extracting(Timeline.Event::kind)
                .contains("MERGE", "COMMIT", "PROGRESS", "REQUIREMENT");
        assertThat(t.events()).filteredOn(e -> e.kind().equals("COMMIT")).extracting(Timeline.Event::title)
                .contains("FT-002 rounding", "FT-002 rounding for fx");
        assertThat(t.events()).filteredOn(e -> e.kind().equals("REQUIREMENT")).singleElement()
                .satisfies(e -> assertThat(e.detail()).contains("监管要求").contains("v2"));
        assertThat(t.events()).extracting(Timeline.Event::at).isSortedAccordingTo((a, b) -> b.compareTo(a));

        // erin's FT-011 was affected by that merge: it shows on her feature's timeline with its handling state.
        Timeline erins = timelines.timeline(projectKey, "FT-011");
        assertThat(erins.events()).filteredOn(e -> e.kind().equals("IMPACT")).singleElement().satisfies(e -> {
            assertThat(e.title()).contains("FT-002-cashflow-rounding");
            assertThat(e.status()).isEqualTo("PENDING");
        });
        assertThat(erins.stage().openImpacts()).isEqualTo(1);

        // develop goes to main: the feature is released, nobody had to say so.
        repo.merge("develop", "main");
        scans.scan(registered.id());
        Timeline released = timelines.timeline(projectKey, "FT-002");
        assertThat(released.stage().code()).isEqualTo("RELEASED");
        assertThat(released.stage().detail()).contains("main");
        assertThat(released.events()).filteredOn(e -> e.kind().equals("MERGE")).first()
                .satisfies(e -> assertThat(e.detail()).contains("已发布到 main"));

        features.update(projectKey, "FT-002", new FeatureService.UpdateFeature(null, null, null, FeatureStatus.DONE, null, null), null);
        assertThat(timelines.stages(projectKey).get("FT-002").code()).isEqualTo("DONE");
    }

    @Test
    void aFeatureWhoseMergeWasRevertedIsBackInDevelopment() throws Exception {
        repo.merge("feature/FT-002-cashflow-rounding", "develop");
        scans.scan(registered.id());
        assertThat(timelines.stages(projectKey).get("FT-002").code()).isEqualTo("INTEGRATED");
        repo.commit("alice", "cashflow/src/B.java", "b", "FT-002 follow-up");
        scans.scan(registered.id());
        repo.revert("alice", repo.head("develop"));
        scans.scan(registered.id());
        // One of the two merges still stands.
        assertThat(timelines.stages(projectKey).get("FT-002").code()).isEqualTo("INTEGRATED");

        repo.checkout("feature/FT-030-direct", true).checkout("develop", false)
                .commit("carol", "cashflow/src/D.java", "d", "FT-030 direct change");
        scans.scan(registered.id());
        assertThat(timelines.stages(projectKey).get("FT-030").code()).isEqualTo("INTEGRATED");
        repo.revert("alice", repo.head("develop"));
        scans.scan(registered.id());
        Timeline.Stage stage = timelines.stages(projectKey).get("FT-030");
        assertThat(stage.code()).isEqualTo("IN_DEVELOPMENT");
        assertThat(stage.detail()).contains("回滚");
    }

    @Test
    void theOverviewPutsWhatNeedsSomeoneFirst() throws Exception {
        long ft002 = features.get(projectId, "FT-002").id();
        long carol = people.byEmail(projectId, "carol@test.local").orElseThrow().id();
        progress.record(new ProgressService.Origin(projectId, ft002, carol, registered.id(), "feature/FT-002-cashflow-rounding",
                "carol@test.local", "mcp"), new ProgressService.NewEntry("取整完成", "补测试", "等 dave 确认口径", null));
        requirements.record(projectKey, "FT-002", new RequirementService.NewChange("取整改为 HALF_EVEN", "监管要求",
                "产品 王芳", "v2"), carol, "MANUAL", null);

        ProjectOverview o = timelines.overview(projectKey);
        assertThat(o.stageCounts()).containsEntry("IN_DEVELOPMENT", 2).containsEntry("NOT_STARTED", 1);

        ProjectOverview.Row ft2 = o.features().stream().filter(r -> r.key().equals("FT-002")).findFirst().orElseThrow();
        assertThat(ft2.attention()).contains("有卡点：等 dave 确认口径");
        assertThat(ft2.latestProgress().summary()).isEqualTo("取整完成");
        assertThat(ft2.latestProgress().nextSteps()).isEqualTo("补测试");
        assertThat(ft2.activeRequirementChanges()).isEqualTo(1);
        assertThat(ft2.latestRequirement().summary()).isEqualTo("取整改为 HALF_EVEN");

        // Erin's branch has had no commit for weeks (the test repository's clock is in early December).
        ProjectOverview.Row ft11 = o.features().stream().filter(r -> r.key().equals("FT-011")).findFirst().orElseThrow();
        assertThat(ft11.attention()).anyMatch(a -> a.endsWith("天没有动静"));

        ProjectOverview.Row ft10 = o.features().stream().filter(r -> r.key().equals("FT-010")).findFirst().orElseThrow();
        assertThat(ft10.ownerName()).isEqualTo("dave");
        assertThat(ft10.attention()).isEmpty();
        assertThat(o.features().getLast().key()).isEqualTo("FT-010");
    }
}
