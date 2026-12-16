package io.featureintel.harness;

import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.impact.NotificationService;
import io.featureintel.impact.NotificationStatus;
import io.featureintel.impact.Views;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.NotFoundException;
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

/** Impact notifications reach the developer inside their AI tool, and they can close the loop from there. */
class ImpactFollowUpTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired PersonService people;
    @Autowired NotificationService notifications;
    @Autowired HarnessService harness;

    @TempDir Path tmp;
    String projectKey;
    long projectId;
    TestRepo repo;
    CodeRepository registered;
    HookRequest.Repo erinsClone;

    /** carol works on FT-002 and erin on FT-011, both in cashflow. carol's work lands on develop. */
    @BeforeEach
    void setUp() throws Exception {
        projectKey = "i-" + UUID.randomUUID().toString().substring(0, 8);
        projectId = projects.create(projectKey, "Impacts", null).id();
        repo = TestRepo.init(tmp.resolve("svc"));
        repo.commit("alice", "cashflow/pom.xml", "<project/>", "init cashflow")
                .checkout("develop", true)
                .commit("alice", "cashflow/src/A.java", "a1", "cashflow work")
                .checkout("feature/FT-002-cashflow-rounding", true)
                .commit("carol", "cashflow/src/A.java", "rounding", "FT-002 rounding")
                .checkout("develop", false)
                .checkout("feature/FT-011-cashflow-netting", true)
                .commit("erin", "cashflow/src/N.java", "netting", "FT-011 netting")
                .checkout("develop", false);
        registered = repositories.register(projectKey, "svc", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());
        repo.merge("feature/FT-002-cashflow-rounding", "develop");
        scans.scan(registered.id());
        erinsClone = new HookRequest.Repo(repo.dir().toString(), null, "feature/FT-011-cashflow-netting", null);
    }

    @AfterEach
    void tearDown() {
        repo.close();
    }

    private HookResponse start(String email) {
        return harness.handle(new HookRequest("claude-code", "SessionStart", "s-" + UUID.randomUUID(), null, erinsClone,
                email, "claude-test", "startup", null, null, null));
    }

    private long erin() {
        return people.byEmail(projectId, "erin@test.local").orElseThrow().id();
    }

    @Test
    void sessionStartTellsTheDeveloperWhatChangedUpstreamAndWhy() {
        Views.NotificationView n = notifications.open(projectId, erin(), 10).getFirst();

        String context = start("erin@test.local").context();

        assertThat(context)
                .contains("FT-011")
                .contains("需要你跟进的上游变更（1 条未处理）")
                .contains("#" + n.id())
                .contains("你的分支改了同一模块")
                .contains("cashflow")
                .contains("update_impact")
                .hasSizeLessThanOrEqualTo(ContextRenderer.MAX_CHARS);
        // Someone without open notifications gets the plain feature context.
        assertThat(start("nobody@test.local").context()).doesNotContain("需要你跟进");
    }

    @Test
    void developerListsAndResolvesTheirImpactFromTheAiTool() {
        HarnessService.ImpactsAnswer list = harness.impacts(null, erinsClone, "Erin@Test.local");
        assertThat(list.project()).isEqualTo(projectKey);
        assertThat(list.notifications()).hasSize(1);
        long id = list.notifications().getFirst().id();
        assertThat(list.text()).contains("#" + id).contains("1 条需要跟进");

        assertThatThrownBy(() -> harness.updateImpact(null, erinsClone, "erin@test.local", id, "resolved", null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("怎么处理");
        assertThatThrownBy(() -> harness.updateImpact(null, erinsClone, "erin@test.local", id, "later", "x"))
                .isInstanceOf(BadRequestException.class);

        harness.updateImpact(null, erinsClone, "erin@test.local", id, "in_progress", null);
        HarnessService.ImpactsAnswer done = harness.updateImpact(null, erinsClone, "erin@test.local", id, "已解决",
                "netting now uses the new rounding");
        assertThat(done.text()).contains("处理中").contains("已解决");

        assertThat(notifications.get(id).status()).isEqualTo(NotificationStatus.RESOLVED);
        assertThat(notifications.history(id)).last().satisfies(t -> {
            assertThat(t.actor()).isEqualTo("AI");
            assertThat(t.actorPerson().id()).isEqualTo(erin());
            assertThat(t.note()).isEqualTo("netting now uses the new rounding");
        });
        assertThat(harness.impacts(null, erinsClone, "erin@test.local").text()).contains("没有需要跟进");
        assertThat(start("erin@test.local").context()).doesNotContain("需要你跟进");
    }

    @Test
    void nobodyCanMoveSomeoneElsesNotification() {
        long erinsNotification = notifications.open(projectId, erin(), 10).getFirst().id();
        // alice maintains cashflow, so she is a recipient too and known to the project.
        assertThatThrownBy(() -> harness.updateImpact(null, erinsClone, "alice@test.local", erinsNotification,
                "ignored", "not mine"))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> harness.impacts(null, erinsClone, "stranger@else.where"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("还没有出现");
        assertThatThrownBy(() -> harness.impacts(null, erinsClone, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("user.email");
        assertThat(notifications.get(erinsNotification).status()).isEqualTo(NotificationStatus.PENDING);
    }
}
