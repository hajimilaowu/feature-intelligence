package io.featureintel.knowledge;

import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What testers and developers actually paste: a business name from the screen, an API path, a stack trace or a ticket
 * id. Each should lead to a person to message, with a backup and their work-chat handle.
 */
class FindOwnerTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired LookupService lookup;
    @Autowired PersonService people;
    @Autowired io.featureintel.feature.FeatureService features;

    @TempDir Path tmp;
    String projectKey;
    CodeRepository registered;

    private static final String CONTROLLER = """
            package com.acme.org;

            /** 岗位管理 */
            @RestController
            @RequestMapping("/api/positions")
            public class PositionController {
                @GetMapping("/{id}")
                Position get(@PathVariable long id) { return service.get(id); }
            }
            """;

    @BeforeEach
    void setUp() throws Exception {
        projectKey = "o-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(projectKey, "HR", null);
        TestRepo repo = TestRepo.init(tmp.resolve("hr"));
        repo.commit("carol", "org/pom.xml", "<project/>", "init org")
                .commit("carol", "org/src/main/java/com/acme/org/PositionController.java", CONTROLLER, "HR-42 岗位管理：岗位列表接口")
                .commit("carol", "org/src/main/java/com/acme/org/PositionService.java", "class PositionService {}", "HR-42 岗位服务")
                .commit("dave", "org/src/main/java/com/acme/org/PositionService.java", "// export", "HR-57 岗位导出")
                .commit("bob", "payroll/pom.xml", "<project/>", "init payroll")
                .commit("bob", "payroll/src/main/java/com/acme/payroll/SlipService.java", "class SlipService {}", "工资条")
                .commit("erin", "web/package.json", "{}", "init web")
                .commit("erin", "web/src/views/PositionList.vue", "<h1>岗位管理</h1>", "position list page");
        registered = repositories.register(projectKey, "hr", repo.dir().toString(), List.of("master"));
        scans.scan(registered.id());
    }

    @Test
    void aBusinessNameFromTheScreenFindsTheModuleAndWhoToMessage() {
        LookupResult r = lookup.lookup(projectKey, "岗位管理页面报错了");
        assertThat(r.intent()).isEqualTo(LookupResult.Intent.OWNER);
        assertThat(r.targets().getFirst().label()).endsWith(":org");
        assertThat(r.contacts()).hasSize(2);
        assertThat(r.contacts().getFirst().name()).isEqualTo("carol");
        assertThat(r.contacts().get(1).name()).isEqualTo("dave");
        assertThat(r.hints()).anyMatch(h -> h.contains("岗位管理") && h.contains("提交说明"));
        assertThat(r.targets()).extracting(LookupResult.Target::label).anyMatch(l -> l.endsWith(":web"));
    }

    @Test
    void anApiPathFindsTheControllerThatDeclaresIt() {
        LookupResult r = lookup.lookup(projectKey, "GET /api/positions/42 返回 500");
        assertThat(r.targets().getFirst().path()).endsWith("PositionController.java");
        assertThat(r.hints().getFirst()).contains("/api/positions/{id}").contains("第 7 行");
        assertThat(r.contacts().getFirst().name()).isEqualTo("carol");
    }

    @Test
    void aStackTraceFindsTheFirstProjectFrame() {
        LookupResult r = lookup.lookup(projectKey, """
                java.lang.IllegalStateException: position not found
                \tat com.acme.org.PositionService.get(PositionService.java:12)
                \tat com.acme.org.PositionController.get(PositionController.java:8)
                \tat org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)
                """);
        assertThat(r.targets().getFirst().path()).endsWith("PositionService.java");
        assertThat(r.hints()).anyMatch(h -> h.startsWith("报错经过的第一处项目代码：PositionService.get"));
    }

    @Test
    void aTicketIdFindsWhoWorkedOnIt() {
        LookupResult r = lookup.lookup(projectKey, "HR-57 是谁做的");
        assertThat(r.contacts().getFirst().name()).isEqualTo("dave");
        assertThat(r.contacts().getFirst().role()).isEqualTo("TICKET_AUTHOR");
        assertThat(r.hints()).anyMatch(h -> h.contains("HR-57") && h.contains("岗位导出"));
    }

    @Test
    void theAnswerSaysHowToReachThemInTheWorkChat() {
        people.setChatHandleByEmail("carol@test.local", "carol.wang");
        LookupResult r = lookup.lookup(projectKey, "谁负责 PositionController");
        LookupResult.Contact carol = r.contacts().getFirst();
        assertThat(carol.chatHandle()).isEqualTo("carol.wang");
        assertThat(carol.chatName()).isEqualTo("工作软件");
        assertThat(carol.email()).isEqualTo("carol@test.local");

        String text = LookupText.render(r);
        assertThat(text.lines().findFirst().orElseThrow()).startsWith("找 carol：");
        assertThat(text).contains("工作软件：carol.wang").contains("carol@test.local");
    }

    @Test
    void nothingFoundSaysSoWithExamples() {
        LookupResult r = lookup.lookup(projectKey, "考勤打卡");
        assertThat(r.contacts()).isEmpty();
        assertThat(LookupText.render(r)).contains("没有找到「考勤打卡」");
    }

    @Test
    void ticketsInCommitMessagesOnTheSharedBranchBecomeFeaturesATesterCanSearchFor() {
        // Once the team's ticket prefix is known (here from one feature added by hand), commits that name a ticket
        // are classified on the next scan: no branch, no upkeep.
        features.create(projectKey, new io.featureintel.feature.FeatureService.CreateFeature("HR-1", "组织架构", null, null,
                null, null));
        scans.scan(registered.id());

        var exportFeature = features.find(projects.getByKey(projectKey).id(), "HR-57").orElseThrow();
        assertThat(exportFeature.name()).isEqualTo("岗位导出");

        LookupResult r = lookup.lookup(projectKey, "岗位导出");
        assertThat(r.targets().getFirst().featureKey()).isEqualTo("HR-57");
        assertThat(r.features().getFirst().name()).isEqualTo("岗位导出");
        assertThat(r.contacts().getFirst().name()).isEqualTo("dave");
        assertThat(r.contacts().getFirst().role()).isEqualTo("FEATURE_OWNER");
    }

    @Test
    void thePersonWhoWroteTheMatchedCodeComesBeforeTheModuleMaintainer() throws Exception {
        String key = "l-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(key, "Ledger", null);
        TestRepo repo = TestRepo.init(tmp.resolve("ledger"));
        repo.commit("mallory", "ledger/pom.xml", "<project/>", "init ledger");
        for (int i = 0; i < 5; i++) {
            repo.commit("mallory", "ledger/src/main/java/com/acme/ledger/LedgerService.java", "class LedgerService { int v = " + i + "; }",
                    "ledger change " + i);
        }
        repo.commit("nina", "ledger/src/main/java/com/acme/ledger/ReconciliationController.java", """
                /** 对账管理 */
                @RestController
                class ReconciliationController {
                    @GetMapping("/api/reconciliations/{id}")
                    Object get(String id) { return null; }
                }
                """, "reconciliation list");
        scans.scan(repositories.register(key, "ledger", repo.dir().toString(), List.of("master")).id());

        LookupResult byWords = lookup.lookup(key, "对账管理报错了");
        assertThat(byWords.contacts()).extracting(LookupResult.Contact::name).containsExactly("nina", "mallory");
        assertThat(byWords.contacts().getFirst().role()).isEqualTo("CODE_AUTHOR");
        assertThat(byWords.contacts().getFirst().reason()).isEqualTo("写了「对账管理」相关的代码（1 次提交）");
        assertThat(byWords.contacts().get(1).role()).isEqualTo("MAINTAINER");

        LookupResult byApi = lookup.lookup(key, "GET /api/reconciliations/7 返回 500");
        assertThat(byApi.contacts().getFirst().name()).isEqualTo("nina");
        assertThat(byApi.contacts().getFirst().reason()).isEqualTo("写的 ReconciliationController.java（1 次提交）");
    }
}
