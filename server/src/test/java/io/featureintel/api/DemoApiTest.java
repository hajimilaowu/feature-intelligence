package io.featureintel.api;

import io.featureintel.support.EmbeddedDatabase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/** End-to-end test over HTTP against the generated demo project. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DemoApiTest {

    record Response(int status, JsonNode body) {
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        registry.add("spring.datasource.url", EmbeddedDatabase::jdbcUrl);
        registry.add("spring.datasource.username", EmbeddedDatabase::user);
        registry.add("spring.datasource.password", EmbeddedDatabase::password);
        Path demoDir = Files.createTempDirectory("fi-demo-api");
        registry.add("fi.demo.enabled", () -> "true");
        registry.add("fi.demo.directory", demoDir::toString);
        registry.add("fi.security.admin-token", () -> ADMIN);
    }

    static final String ADMIN = "test-admin-secret";
    String token;

    @Autowired Environment environment;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    Response call(String method, String path, String body, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        for (int i = 0; i < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        HttpResponse<String> res = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(res.statusCode(), res.body().isBlank() ? null : json.readTree(res.body()));
    }

    static List<JsonNode> list(JsonNode node) {
        return StreamSupport.stream(node.spliterator(), false).toList();
    }

    @BeforeAll
    void bootstrap() throws Exception {
        Response r = call("POST", "/api/v1/demo/bootstrap?reset=true", null);
        assertThat(r.status()).isEqualTo(200);
        Response created = call("POST", "/api/v1/admin/tokens", "{\"name\":\"api test\"}", "X-Admin-Token", ADMIN);
        assertThat(created.status()).isEqualTo(201);
        token = created.body().get("token").asString();
    }

    Response ingest(String path, String body) throws Exception {
        return call("POST", path, body, "Authorization", "Bearer " + token);
    }

    long personId(String handle) throws Exception {
        return list(call("GET", "/api/v1/projects/fintrade/people", null).body()).stream()
                .filter(p -> p.get("primaryEmail").asString().equals(handle + "@demo.local"))
                .findFirst().orElseThrow().get("id").asLong();
    }

    @Test
    void featureMapShowsDomainsFeaturesAndOwners() throws Exception {
        Response r = call("GET", "/api/v1/projects/fintrade/map", null);
        assertThat(r.status()).isEqualTo(200);
        JsonNode stats = r.body().get("stats");
        assertThat(stats.get("repositories").asInt()).isEqualTo(3);
        assertThat(stats.get("features").asInt()).isEqualTo(10);
        assertThat(stats.get("draftFeatures").asInt()).isEqualTo(1);
        assertThat(stats.get("people").asInt()).isEqualTo(11);

        List<String> domains = list(r.body().get("domains")).stream().map(d -> d.get("name").asString()).toList();
        assertThat(domains).contains("交易业务", "资金业务", "公共能力", "未归类");

        JsonNode limit = list(r.body().get("modules")).stream()
                .filter(m -> m.get("path").asString().equals("limit")).findFirst().orElseThrow();
        assertThat(limit.get("maintainer").get("person").get("email").asString()).isEqualTo("zhao.lei@demo.local");
        assertThat(list(limit.get("codeowners"))).extracting(o -> o.get("person").get("email").asString())
                .contains("huang.li@demo.local");
        assertThat(limit.get("maintainer").get("evidence").has("commits")).isTrue();
    }

    @Test
    void theProjectOverviewCoversEveryFeature() throws Exception {
        Response r = call("GET", "/api/v1/projects/fintrade/overview", null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(list(r.body().get("features"))).hasSizeGreaterThanOrEqualTo(10);
        assertThat(list(r.body().get("features"))).anyMatch(f -> f.get("latestProgress").isObject());
        assertThat(list(r.body().get("features"))).anyMatch(f -> f.get("activeRequirementChanges").asInt() > 0);
    }

    @Test
    void crossRepositoryFeatureLinksBothBranches() throws Exception {
        Response r = call("GET", "/api/v1/projects/fintrade/features/FT-001", null);
        assertThat(r.status()).isEqualTo(200);
        List<String> branches = list(r.body().get("branches")).stream()
                .map(b -> b.get("repositoryName").asString() + ":" + b.get("branchName").asString()).toList();
        assertThat(branches).contains("trade-core:feature/FT-001-swap-trade-v2", "platform:feature/FT-001-swap-limit-check");
        assertThat(r.body().get("feature").get("ownerPersonId").isNull()).isFalse();
    }

    @Test
    void branchContextIsolatesPersonalWork() throws Exception {
        Response personal = call("GET", "/api/v1/context/branch?project=fintrade&repository=treasury&branch=feature/FT-002-cashflow-rounding", null);
        assertThat(personal.status()).isEqualTo(200);
        assertThat(personal.body().get("stage").asString()).isEqualTo("PERSONAL");
        assertThat(personal.body().get("featureKey").asString()).isEqualTo("FT-002");

        Response shared = call("GET", "/api/v1/context/branch?project=fintrade&repository=treasury&branch=develop", null);
        assertThat(shared.body().get("stage").asString()).isEqualTo("SHARED");
    }

    @Test
    void featureCrudWithOptimisticLockingAndProblemDetails() throws Exception {
        Response created = call("POST", "/api/v1/projects/fintrade/features",
                "{\"key\":\"FT-101\",\"name\":\"API 测试功能\",\"description\":\"created by test\"}");
        assertThat(created.status()).isEqualTo(201);
        int version = created.body().get("version").asInt();

        Response updated = call("PATCH", "/api/v1/projects/fintrade/features/FT-101", "{\"name\":\"改名\"}",
                "If-Match", String.valueOf(version));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("name").asString()).isEqualTo("改名");

        Response stale = call("PATCH", "/api/v1/projects/fintrade/features/FT-101", "{\"name\":\"冲突\"}",
                "If-Match", String.valueOf(version));
        assertThat(stale.status()).isEqualTo(409);

        Response dep = call("POST", "/api/v1/projects/fintrade/features/FT-101/dependencies", "{\"dependsOn\":\"FT-001\"}");
        assertThat(dep.status()).isIn(200, 201);

        Response duplicate = call("POST", "/api/v1/projects/fintrade/features", "{\"key\":\"FT-101\",\"name\":\"x\"}");
        assertThat(duplicate.status()).isEqualTo(409);

        Response invalid = call("POST", "/api/v1/projects/fintrade/features", "{\"key\":\"not valid\",\"name\":\"x\"}");
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.body().get("detail").asString()).isNotBlank();

        Response missing = call("GET", "/api/v1/projects/fintrade/features/FT-999", null);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.body().get("status").asInt()).isEqualTo(404);
    }

    @Test
    void myFeaturesFilterByOwner() throws Exception {
        long zhangWei = list(call("GET", "/api/v1/projects/fintrade/people", null).body()).stream()
                .filter(p -> p.get("primaryEmail").asString().equals("zhang.wei@demo.local"))
                .findFirst().orElseThrow().get("id").asLong();
        Response r = call("GET", "/api/v1/projects/fintrade/features?owner=" + zhangWei, null);
        assertThat(r.status()).isEqualTo(200);
        List<JsonNode> mine = new ArrayList<>(list(r.body()));
        assertThat(mine).isNotEmpty().allSatisfy(f -> assertThat(f.get("ownerPersonId").asLong()).isEqualTo(zhangWei));
    }

    @Test
    void hookEndpointInjectsContextAndRecordsSession() throws Exception {
        JsonNode treasury = list(call("GET", "/api/v1/projects/fintrade/repositories", null).body()).stream()
                .filter(r -> r.get("name").asString().equals("treasury")).findFirst().orElseThrow();
        String root = treasury.get("localPath").asString();
        String start = """
                {"tool":"claude-code","event":"SessionStart","sessionId":"api-test-1","userEmail":"zhang.wei@demo.local",
                 "repository":{"root":"%s","branch":"feature/FT-002-cashflow-rounding"}}""".formatted(root);
        Response r = ingest("/api/v1/harness/hooks", start);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("recognized").asBoolean()).isTrue();
        assertThat(r.body().get("featureKey").asString()).isEqualTo("FT-002");
        assertThat(r.body().get("context").asString()).contains("FT-002");

        String edit = """
                {"tool":"claude-code","event":"PostToolUse","sessionId":"api-test-1","toolName":"Edit",
                 "files":["cashflow/src/main/java/Cashflow.java"],
                 "repository":{"root":"%s","branch":"feature/FT-002-cashflow-rounding"}}""".formatted(root);
        assertThat(ingest("/api/v1/harness/hooks", edit).status()).isEqualTo(200);

        Response sessions = call("GET", "/api/v1/projects/fintrade/harness/sessions?feature=FT-002", null);
        assertThat(sessions.status()).isEqualTo(200);
        JsonNode session = list(sessions.body()).stream()
                .filter(s -> s.get("tool").asString().equals("claude-code")).findFirst().orElseThrow();
        assertThat(session.get("fileEdits").asInt()).isEqualTo(1);
        assertThat(session.get("personName").asString()).isNotBlank();

        Response bad = ingest("/api/v1/harness/hooks", "{\"tool\":\"x\",\"event\":\"Nope\",\"sessionId\":\"1\",\"repository\":{\"root\":\"/x\"}}");
        assertThat(bad.status()).isEqualTo(400);
    }

    @Test
    void lookupFromTheCommandLineAnswersWhoToMessageAsText() throws Exception {
        JsonNode treasury = list(call("GET", "/api/v1/projects/fintrade/repositories", null).body()).stream()
                .filter(r -> r.get("name").asString().equals("treasury")).findFirst().orElseThrow();
        String body = """
                {"repository":{"root":"%s"},"question":"谁负责 AccountingService"}""".formatted(treasury.get("localPath").asString());
        assertThat(call("POST", "/api/v1/harness/lookup", body).status()).isEqualTo(401);

        Response r = ingest("/api/v1/harness/lookup", body);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("project").asString()).isEqualTo("fintrade");
        assertThat(r.body().get("text").asString()).startsWith("找 ");
        assertThat(r.body().get("result").get("contacts").size()).isGreaterThanOrEqualTo(1);
        assertThat(r.body().get("result").get("contacts").get(0).get("email").asString()).contains("@");

        assertThat(ingest("/api/v1/harness/lookup", "{\"question\":\" \"}").status()).isEqualTo(400);
    }

    @Test
    void impactEndpointsForAiToolsNeedATokenAndAKnownEmail() throws Exception {
        String body = """
                {"project":"fintrade","userEmail":"nobody@nowhere.example"}""";
        assertThat(call("POST", "/api/v1/harness/impacts", body).status()).isEqualTo(401);
        assertThat(call("POST", "/api/v1/harness/impacts/1", body).status()).isEqualTo(401);
        Response r = ingest("/api/v1/harness/impacts", body);
        assertThat(r.status()).isEqualTo(400);
        assertThat(ingest("/api/v1/harness/impacts/1", body).status()).isEqualTo(400);
    }

    @Test
    void hookScriptCanBeDownloaded() throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(
                "http://localhost:" + environment.getProperty("local.server.port") + "/api/v1/harness/fi-hook.py")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).startsWith("#!/usr/bin/env python3").contains("def run_hook");
    }

    @Test
    void ingestEndpointsNeedAValidToken() throws Exception {
        String body = "{\"tool\":\"claude-code\",\"event\":\"SessionStart\",\"sessionId\":\"t\",\"repository\":{\"root\":\"/x\"}}";
        assertThat(call("POST", "/api/v1/harness/hooks", body).status()).isEqualTo(401);
        assertThat(call("POST", "/api/v1/harness/context", body, "X-FI-Token", "fi_wrong").status()).isEqualTo(401);
        assertThat(call("POST", "/api/v1/webhooks/ci", "{}").status()).isEqualTo(401);

        assertThat(call("GET", "/api/v1/admin/tokens", null).status()).isEqualTo(403);
        assertThat(call("GET", "/api/v1/admin/tokens", null, "X-Admin-Token", "wrong").status()).isEqualTo(403);
        Response created = call("POST", "/api/v1/admin/tokens", "{\"name\":\"short lived\"}", "X-Admin-Token", ADMIN);
        String temporary = created.body().get("token").asString();
        assertThat(call("POST", "/api/v1/harness/context", body, "X-FI-Token", temporary).status()).isEqualTo(200);
        Response listed = call("GET", "/api/v1/admin/tokens", null, "X-Admin-Token", ADMIN);
        assertThat(listed.body().toString()).doesNotContain(temporary);

        long id = created.body().get("info").get("id").asLong();
        assertThat(call("DELETE", "/api/v1/admin/tokens/" + id, null, "X-Admin-Token", ADMIN).status()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/harness/context", body, "X-FI-Token", temporary).status()).isEqualTo(401);
        // Reading the project stays open; only machine ingest endpoints need a token.
        assertThat(call("GET", "/api/v1/projects/fintrade/changes", null).status()).isEqualTo(200);
    }

    @Test
    void demoShowsMergeFailingChangeAndItsRevert() throws Exception {
        List<JsonNode> changes = list(call("GET", "/api/v1/projects/fintrade/changes", null).body());
        assertThat(changes).extracting(c -> c.get("kind").asString() + "/" + c.get("status").asString())
                .containsExactly("REVERT/ACTIVE", "MERGE/REVERTED", "MERGE/ACTIVE");
        JsonNode merge = changes.get(2);
        assertThat(merge.get("featureKey").asString()).isEqualTo("FT-005");
        assertThat(merge.get("ci").get("state").asString()).isEqualTo("SUCCESS");
        assertThat(changes.get(1).get("ci").get("state").asString()).isEqualTo("FAILURE");
        assertThat(changes).allSatisfy(c -> assertThat(c.get("repository").asString()).isEqualTo("platform"));

        long zhao = personId("zhao.lei");
        List<JsonNode> mine = list(call("GET", "/api/v1/projects/fintrade/notifications?recipient=" + zhao, null).body());
        assertThat(mine).extracting(n -> n.get("status").asString())
                .contains("PENDING", "RESOLVED", "IN_PROGRESS");
        JsonNode reverted = mine.stream().filter(n -> n.get("change").isObject())
                .filter(n -> n.get("change").get("kind").asString().equals("REVERT")).findFirst().orElseThrow();
        assertThat(reverted.get("reasons").get(0).get("kind").asString()).isEqualTo("HANDLED_CHANGE_REVERTED");
        // zhao owns 授信 (FT-007), which depends on the rule engine whose requirement changed in the demo.
        assertThat(mine).filteredOn(n -> n.get("requirement").isObject()).singleElement().satisfies(n -> {
            assertThat(n.get("requirement").get("featureKey").asString()).isEqualTo("FT-005");
            assertThat(n.get("reasons").get(0).get("kind").asString()).isEqualTo("DEPENDS_ON_CHANGED_REQUIREMENT");
        });

        // Open notifications about the reverted change were closed by the system.
        long zhang = personId("zhang.wei");
        JsonNode closed = list(call("GET", "/api/v1/projects/fintrade/notifications?recipient=" + zhang + "&status=resolved", null).body())
                .getFirst();
        assertThat(closed.get("note").asString()).contains("已被回滚");
        List<JsonNode> history = list(call("GET", "/api/v1/notifications/" + closed.get("id").asLong() + "/history", null).body());
        assertThat(history.getLast().get("actor").asString()).isEqualTo("SYSTEM");
    }

    @Test
    void aPersonalTokenActsAsItsOwnerWhateverEmailTheClientSends() throws Exception {
        Response created = call("POST", "/api/v1/admin/tokens",
                "{\"name\":\"zhao laptop\",\"ownerEmail\":\"Zhao.Lei@demo.local\"}", "X-Admin-Token", ADMIN);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().get("info").get("ownerEmail").asString()).isEqualTo("zhao.lei@demo.local");
        String personal = created.body().get("token").asString();

        // The client claims to be someone else; the token decides.
        Response r = call("POST", "/api/v1/harness/impacts", "{\"project\":\"fintrade\",\"userEmail\":\"zhang.wei@demo.local\"}",
                "Authorization", "Bearer " + personal);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("text").asString()).startsWith("赵磊");
        // A machine token still takes the email at its word (fi.security.personal-tokens=optional).
        Response shared = ingest("/api/v1/harness/impacts", "{\"project\":\"fintrade\",\"userEmail\":\"zhang.wei@demo.local\"}");
        assertThat(shared.body().get("text").asString()).startsWith("张伟");
        // Self-service needs sign-in.
        assertThat(call("POST", "/api/v1/me/tokens", "{}").status()).isEqualTo(403);
    }

    @Test
    void featureTimelineShowsProgressRequirementChangesAndStage() throws Exception {
        Response r = call("GET", "/api/v1/projects/fintrade/features/FT-008/timeline", null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("stage").get("blockers").asString()).contains("预警阈值");
        List<JsonNode> events = list(r.body().get("events"));
        assertThat(events).extracting(e -> e.get("kind").asString()).contains("PROGRESS");

        List<JsonNode> ruleEngine = list(call("GET", "/api/v1/projects/fintrade/features/FT-005/timeline", null).body().get("events"));
        assertThat(ruleEngine).extracting(e -> e.get("kind").asString()).contains("REQUIREMENT", "MERGE");

        JsonNode stages = call("GET", "/api/v1/projects/fintrade/feature-stages", null).body();
        assertThat(stages.get("FT-008").get("code").asString()).isNotBlank();
        assertThat(stages.size()).isGreaterThanOrEqualTo(9);
    }

    @Test
    void notificationCanBeIgnoredWithAReasonAndReopened() throws Exception {
        long zhang = personId("zhang.wei");
        JsonNode pending = list(call("GET", "/api/v1/projects/fintrade/notifications?recipient=" + zhang + "&status=PENDING", null).body())
                .getFirst();
        String path = "/api/v1/notifications/" + pending.get("id").asLong();
        long version = pending.get("version").asLong();

        assertThat(call("PATCH", path, "{\"status\":\"IGNORED\"}").status()).isEqualTo(400);
        Response ignored = call("PATCH", path, "{\"status\":\"IGNORED\",\"note\":\"互换不使用新的 DSL\",\"actorPersonId\":" + zhang + "}",
                "If-Match", String.valueOf(version));
        assertThat(ignored.status()).isEqualTo(200);
        assertThat(ignored.body().get("status").asString()).isEqualTo("IGNORED");
        assertThat(call("PATCH", path, "{\"status\":\"PENDING\"}", "If-Match", String.valueOf(version)).status()).isEqualTo(409);
        assertThat(call("PATCH", path, "{\"status\":\"BOGUS\"}").status()).isEqualTo(400);
        Response reopened = call("PATCH", path, "{\"status\":\"PENDING\"}");
        assertThat(reopened.body().get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void webhooksRecordCiAndTriggerScans() throws Exception {
        JsonNode platform = list(call("GET", "/api/v1/projects/fintrade/repositories", null).body()).stream()
                .filter(r -> r.get("name").asString().equals("platform")).findFirst().orElseThrow();
        String revertSha = list(call("GET", "/api/v1/projects/fintrade/changes", null).body()).getFirst().get("sha").asString();

        // GitHub commit status payload, matched by the repository's clone location.
        String status = """
                {"sha":"%s","state":"pending","context":"security-scan","target_url":"https://ci.example/7",
                 "repository":{"clone_url":"%s"}}""".formatted(revertSha, platform.get("location").asString());
        Response ci = ingest("/api/v1/webhooks/ci", status);
        assertThat(ci.status()).isEqualTo(200);
        assertThat(ci.body().get("state").asString()).isEqualTo("PENDING");
        JsonNode revert = list(call("GET", "/api/v1/projects/fintrade/changes", null).body()).getFirst();
        assertThat(revert.get("ci").get("state").asString()).isEqualTo("PENDING");

        Response unknown = ingest("/api/v1/webhooks/ci", "{\"repository\":\"nope\",\"sha\":\"abcdef1\",\"state\":\"success\"}");
        assertThat(unknown.status()).isEqualTo(404);

        String location = platform.get("location").asString();
        Response push = ingest("/api/v1/webhooks/git",
                "{\"ref\":\"refs/heads/develop\",\"repository\":{\"git_http_url\":\"%s\"}}".formatted(location));
        assertThat(push.status()).isEqualTo(200);
        assertThat(list(push.body().get("scanned"))).singleElement()
                .satisfies(s -> assertThat(s.get("repositoryName").asString()).isEqualTo("platform"));
    }

    Response lookup(String q) throws Exception {
        return call("GET", "/api/v1/projects/fintrade/lookup?q=" + java.net.URLEncoder.encode(q, java.nio.charset.StandardCharsets.UTF_8), null);
    }

    @Test
    void lookupFindsTheOwnerOfAClassWithEvidence() throws Exception {
        Response r = lookup("谁负责 TradeLedgerService？");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("intent").asString()).isEqualTo("OWNER");
        JsonNode target = r.body().get("targets").get(0);
        assertThat(target.get("kind").asString()).isEqualTo("FILE");
        assertThat(target.get("path").asString()).isEqualTo("trade-ledger/src/main/java/com/demo/trade/ledger/TradeLedgerService.java");
        assertThat(list(target.get("modules"))).extracting(JsonNode::asString).containsExactly("trade-core:trade-ledger");
        JsonNode maintainer = list(r.body().get("owners")).stream()
                .filter(o -> o.get("role").asString().equals("MAINTAINER")).findFirst().orElseThrow();
        assertThat(maintainer.get("email").asString()).isEqualTo("li.na@demo.local");
        assertThat(maintainer.get("evidence").get("commits").asInt()).isPositive();
        assertThat(r.body().get("answer").asString()).startsWith("TradeLedgerService.java ").contains("李娜").contains("维护");
        assertThat(list(r.body().get("recentChanges"))).isNotEmpty();
    }

    @Test
    void lookupPointsOutAStaleCodeownersEntry() throws Exception {
        Response r = lookup("额度谁负责");
        JsonNode target = r.body().get("targets").get(0);
        assertThat(target.get("kind").asString()).isEqualTo("FEATURE");
        assertThat(target.get("featureKey").asString()).isEqualTo("FT-008");
        // The feature owner is huang.li, the code is now maintained by zhao.lei, and CODEOWNERS still names huang.li.
        assertThat(r.body().get("answer").asString()).contains("黄丽").contains("赵磊").contains("CODEOWNERS");
    }

    @Test
    void lookupListsRecentChangesNewestFirst() throws Exception {
        Response r = lookup("最近谁改了 limit");
        assertThat(r.body().get("intent").asString()).isEqualTo("RECENT");
        assertThat(r.body().get("targets").get(0).get("label").asString()).isEqualTo("platform:limit");
        List<JsonNode> recent = list(r.body().get("recentChanges")).stream()
                .filter(c -> c.get("target").asString().equals("platform:limit")).toList();
        assertThat(recent).isNotEmpty();
        assertThat(recent).extracting(c -> c.get("committedAt").asString())
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(recent.getFirst().get("personId").isNull()).isFalse();
        assertThat(r.body().get("answer").asString()).startsWith("最近一次修改是");
    }

    @Test
    void lookupFollowsTheDependencyGraphBothWays() throws Exception {
        Response r = lookup("谁依赖 FT-006");
        assertThat(r.body().get("intent").asString()).isEqualTo("DEPENDENTS");
        assertThat(list(r.body().get("dependents"))).extracting(d -> d.get("featureKey").asString())
                .contains("FT-001", "FT-002", "FT-003", "FT-005");
        assertThat(r.body().get("answer").asString()).startsWith("依赖 FT-006 公共框架 的有");

        Response ledger = lookup("交易台账依赖哪些");
        assertThat(list(ledger.body().get("dependents")))
                .anySatisfy(d -> {
                    assertThat(d.get("featureKey").asString()).isEqualTo("FT-006");
                    assertThat(d.get("relation").asString()).isEqualTo("TARGET_DEPENDS_ON");
                });
        assertThat(ledger.body().get("answer").asString()).contains("它自己依赖 FT-006 公共框架");
    }

    @Test
    void lookupExamplesComeFromTheDemoProject() throws Exception {
        Response r = call("GET", "/api/v1/projects/fintrade/lookup/examples", null);
        assertThat(r.status()).isEqualTo(200);
        List<String> examples = list(r.body()).stream().map(JsonNode::asString).toList();
        assertThat(examples).hasSize(4);
        for (String q : examples) {
            assertThat(list(lookup(q).body().get("targets"))).as(q).isNotEmpty();
        }
        // The first example is a feature's name as people say it, and it leads to someone to message.
        JsonNode byName = lookup(examples.getFirst()).body();
        assertThat(examples.getFirst()).doesNotStartWith("谁");
        assertThat(list(byName.get("contacts"))).isNotEmpty();
        assertThat(list(byName.get("features"))).isNotEmpty();
    }

    @Test
    void aLongQuestionSuchAsAStackTraceIsPosted() throws Exception {
        String trace = "java.lang.IllegalStateException: boom\\n" + "\\tat com.example.Unknown.run(Unknown.java:1)\\n".repeat(100);
        Response r = call("POST", "/api/v1/projects/fintrade/lookup", "{\"q\":\"" + trace + "\"}");
        assertThat(r.status()).isEqualTo(200);
        assertThat(list(r.body().get("hints")).getFirst().asString()).contains("不在这个项目的代码里");
    }

    @Test
    void lookupSaysWhatToTryWhenNothingMatches() throws Exception {
        Response r = lookup("谁负责 NoSuchThing");
        assertThat(r.status()).isEqualTo(200);
        assertThat(list(r.body().get("targets"))).isEmpty();
        assertThat(r.body().get("answer").isNull()).isTrue();
        assertThat(list(r.body().get("hints")).getFirst().asString()).contains("NoSuchThing");
        assertThat(lookup("   ").status()).isEqualTo(400);
    }

    @Test
    void changeSuggestsTestsWithReasons() throws Exception {
        JsonNode change = list(call("GET", "/api/v1/projects/fintrade/changes?limit=50", null).body()).stream()
                .filter(c -> c.get("title").asString().contains("Release limit on early termination") && c.get("kind").asString().equals("MERGE"))
                .findFirst().orElseThrow();
        Response r = call("GET", "/api/v1/changes/" + change.get("eventId").asLong() + "/tests", null);
        assertThat(r.status()).isEqualTo(200);
        List<JsonNode> tests = list(r.body().get("tests"));
        JsonNode first = tests.getFirst();
        assertThat(first.get("path").asString()).isEqualTo("limit/src/test/java/com/demo/platform/limit/LimitServiceTest.java");
        assertThat(first.get("score").asInt()).isEqualTo(100);
        assertThat(list(first.get("reasons"))).extracting(x -> x.get("kind").asString())
                .contains("CHANGED_IN_THIS_CHANGE", "TESTS_CHANGED_CLASS");
        JsonNode flow = tests.stream().filter(t -> t.get("name").asString().equals("LimitFlowIT")).findFirst().orElseThrow();
        assertThat(list(flow.get("reasons"))).extracting(x -> x.get("kind").asString()).contains("SAME_MODULE", "CO_CHANGED");
        // FT-001 and FT-004 depend on FT-008 and live in trade-core: their tests are suggested too, ranked lower.
        assertThat(tests).anySatisfy(t -> {
            assertThat(t.get("repository").asString()).isEqualTo("trade-core");
            assertThat(list(t.get("reasons"))).extracting(x -> x.get("kind").asString()).containsExactly("DEPENDENT_FEATURE");
            assertThat(t.get("score").asInt()).isLessThan(first.get("score").asInt());
        });
        assertThat(list(r.body().get("commands"))).anySatisfy(c -> assertThat(c.get("command").asString())
                .startsWith("mvn -pl limit test -Dtest=").contains("LimitServiceTest").contains("LimitFlowIT"));
        assertThat(call("GET", "/api/v1/changes/999999/tests", null).status()).isEqualTo(404);
    }
}
