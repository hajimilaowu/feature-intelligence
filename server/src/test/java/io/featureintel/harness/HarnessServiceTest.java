package io.featureintel.harness;

import io.featureintel.feature.FeatureService;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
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

class HarnessServiceTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired FeatureService features;
    @Autowired HarnessService harness;
    @Autowired JdbcClient jdbc;

    @TempDir Path tmp;
    String projectKey;
    TestRepo repo;
    CodeRepository registered;

    @BeforeEach
    void setUp() throws Exception {
        projectKey = "h-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(projectKey, "Harness", null);
        repo = TestRepo.init(tmp.resolve("svc"));
        repo.commit("alice", "cashflow/pom.xml", "<project/>", "init cashflow")
                .commit("bob", "ledger/pom.xml", "<project/>", "init ledger")
                .checkout("develop", true)
                .commit("alice", "cashflow/src/A.java", "a1", "cashflow work")
                .checkout("feature/FT-002-cashflow-rounding", true)
                .commit("carol", "cashflow/src/A.java", "rounding", "FT-002 rounding")
                .checkout("develop", false);
        registered = repositories.register(projectKey, "svc", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());
    }

    HookRequest event(String event, String sessionId, String branch, List<String> files) {
        return new HookRequest("claude-code", event, sessionId, null,
                new HookRequest.Repo(repo.dir().toString(), null, branch, null),
                "carol@test.local", "claude-test", "startup", files.isEmpty() ? null : "Edit", files, "prompt_input_exit");
    }

    String sid() {
        return "s-" + UUID.randomUUID();
    }

    @Test
    void sessionOnPersonalFeatureBranchGetsFeatureContext() {
        HookResponse r = harness.handle(event("SessionStart", sid(), "feature/FT-002-cashflow-rounding", List.of()));
        assertThat(r.recognized()).isTrue();
        assertThat(r.featureKey()).isEqualTo("FT-002");
        assertThat(r.stage()).isEqualTo("PERSONAL");
        assertThat(r.context())
                .contains("FT-002")
                .contains("个人分支")
                .contains("cashflow")
                .hasSizeLessThanOrEqualTo(ContextRenderer.MAX_CHARS);
    }

    @Test
    void sessionStartedBeforeTheBranchAndAuthorWereKnownIsLinkedByTheNextScan() throws Exception {
        String sid = sid();
        String branch = "feature/FT-020-fx-rounding";
        HookRequest start = new HookRequest("claude-code", "SessionStart", sid, null,
                new HookRequest.Repo(repo.dir().toString(), null, branch, null),
                "Dave@Test.local", "claude-test", "startup", null, null, null);
        assertThat(harness.handle(start).context()).contains("还没有这个 Feature");
        assertThat(harness.sessions(projectKey, null, null, 10)).singleElement().satisfies(s -> {
            assertThat(s.featureKey()).isNull();
            assertThat(s.personId()).isNull();
        });

        // Dave commits on the new branch and pushes it; the next scan discovers both him and FT-020.
        repo.checkout(branch, true).commit("dave", "cashflow/src/R.java", "round", "FT-020 rounding").checkout("develop", false);
        scans.scan(registered.id());

        assertThat(harness.sessions(projectKey, null, null, 10)).singleElement().satisfies(s -> {
            assertThat(s.featureKey()).isEqualTo("FT-020");
            assertThat(s.personName()).isEqualTo("dave");
        });
        assertThat(harness.sessions(projectKey, "FT-020", null, 10)).hasSize(1);
    }

    @Test
    void sharedBranchContextWarnsThatChangesAffectEveryone() {
        HookResponse r = harness.handle(event("SessionStart", sid(), "develop", List.of()));
        assertThat(r.stage()).isEqualTo("SHARED");
        assertThat(r.featureKey()).isNull();
        assertThat(r.context()).contains("共享分支");
    }

    @Test
    void editsAreRecordedWithModulesAndSessionIsLinkedToPersonAndFeature() {
        String sid = sid();
        String branch = "feature/FT-002-cashflow-rounding";
        harness.handle(event("SessionStart", sid, branch, List.of()));
        harness.handle(event("PostToolUse", sid, branch, List.of("cashflow/src/A.java", "/etc/passwd", "../x", "ledger/src/L.java")));
        harness.handle(event("PostToolUse", sid, branch, List.of("cashflow/src/A.java")));
        harness.handle(event("Stop", sid, branch, List.of()));
        harness.handle(event("SessionEnd", sid, branch, List.of()));

        List<SessionView> sessions = harness.sessions(projectKey, "FT-002", null, 10);
        assertThat(sessions).singleElement().satisfies(s -> {
            assertThat(s.tool()).isEqualTo("claude-code");
            assertThat(s.personName()).isNotNull();
            assertThat(s.model()).isEqualTo("claude-test");
            assertThat(s.fileEdits()).isEqualTo(3);
            assertThat(s.files()).containsExactly("cashflow/src/A.java", "ledger/src/L.java");
            assertThat(s.modules()).containsExactlyInAnyOrder("cashflow", "ledger");
            assertThat(s.endedAt()).isNotNull();
            assertThat(s.endReason()).isEqualTo("prompt_input_exit");
        });

        long carol = sessions.getFirst().personId();
        assertThat(harness.sessions(projectKey, null, carol, 10)).hasSize(1);
        Long events = jdbc.sql("select count(*) from development_event e join harness_session s on s.id = e.session_id where s.external_session_id = ?")
                .param(sid).query(Long.class).single();
        assertThat(events).isEqualTo(5); // start, 3 edits, end
    }

    @Test
    void resumedSessionIsReopenedNotDuplicated() {
        String sid = sid();
        harness.handle(event("SessionStart", sid, "develop", List.of()));
        harness.handle(event("SessionEnd", sid, "develop", List.of()));
        harness.handle(event("SessionStart", sid, "feature/FT-002-cashflow-rounding", List.of()));
        List<SessionView> all = harness.sessions(projectKey, null, null, 10);
        assertThat(all).singleElement().satisfies(s -> {
            assertThat(s.endedAt()).isNull();
            assertThat(s.featureKey()).isEqualTo("FT-002");
        });
    }

    @Test
    void unknownPersonIsNeverCreated() {
        long before = jdbc.sql("select count(*) from person").query(Long.class).single();
        HookRequest stranger = new HookRequest("codex", "SessionStart", sid(), null,
                new HookRequest.Repo(repo.dir().toString(), null, "develop", null), "stranger@else.where", null, "startup",
                null, null, null);
        HookResponse r = harness.handle(stranger);
        assertThat(r.recognized()).isTrue();
        assertThat(jdbc.sql("select count(*) from person").query(Long.class).single()).isEqualTo(before);
        assertThat(harness.sessions(projectKey, null, null, 10).getFirst().personId()).isNull();
    }

    @Test
    void unregisteredRepositoryIsReportedButNotRecorded() {
        HookRequest other = new HookRequest("claude-code", "SessionStart", sid(), null,
                new HookRequest.Repo(tmp.resolve("not-registered").toString(), null, "main", null), null, null, null, null, null, null);
        HookResponse r = harness.handle(other);
        assertThat(r.recognized()).isFalse();
        assertThat(r.context()).isNull();
        assertThat(r.message()).contains("not registered");
    }

    @Test
    void previewRecordsNothingAndBadRequestsAreRejected() {
        long before = jdbc.sql("select count(*) from harness_session").query(Long.class).single();
        HookResponse preview = harness.preview(event("Preview", "preview", "feature/FT-002-cashflow-rounding", List.of()));
        assertThat(preview.context()).contains("FT-002");
        assertThat(jdbc.sql("select count(*) from harness_session").query(Long.class).single()).isEqualTo(before);

        assertThatThrownBy(() -> harness.handle(event("UserPromptSubmit", sid(), "develop", List.of())))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> harness.handle(new HookRequest("claude-code", "SessionStart", null, null,
                new HookRequest.Repo(repo.dir().toString(), null, "develop", null), null, null, null, null, null, null)))
                .isInstanceOf(BadRequestException.class);
    }
}
