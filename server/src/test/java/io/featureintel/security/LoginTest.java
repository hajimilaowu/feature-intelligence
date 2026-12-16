package io.featureintel.security;

import io.featureintel.support.EmbeddedDatabase;
import no.nav.security.mock.oauth2.MockOAuth2Server;
import no.nav.security.mock.oauth2.token.DefaultOAuth2TokenCallback;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * People sign in through a real OpenID Connect authorization-code flow against a local mock provider: the API is
 * closed until they do, they are linked to their commits by email, and they act as themselves.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LoginTest {

    static final MockOAuth2Server provider = new MockOAuth2Server();
    static final String WEBHOOK_SECRET = "github-webhook-test-secret";

    static {
        provider.start(0);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        registry.add("spring.datasource.url", EmbeddedDatabase::jdbcUrl);
        registry.add("spring.datasource.username", EmbeddedDatabase::user);
        registry.add("spring.datasource.password", EmbeddedDatabase::password);
        Path demoDir = Files.createTempDirectory("fi-login");
        registry.add("fi.demo.enabled", () -> "true");
        registry.add("fi.demo.bootstrap-on-start", () -> "true");
        registry.add("fi.demo.directory", demoDir::toString);
        registry.add("fi.security.ingest-auth", () -> "required");
        registry.add("fi.security.github-webhook-secret", () -> WEBHOOK_SECRET);
        registry.add("fi.security.oidc.issuer-uri", () -> provider.issuerUrl("company").toString());
        registry.add("fi.security.oidc.client-id", () -> "feature-intelligence");
        registry.add("fi.security.oidc.client-secret", () -> "client-secret");
    }

    @AfterAll
    void stop() {
        provider.shutdown();
    }

    @Autowired Environment environment;
    final JsonMapper json = JsonMapper.builder().build();

    record Response(int status, String body, HttpResponse<String> raw) {
        JsonNode json() {
            return JsonMapper.builder().build().readTree(body);
        }
    }

    /** A browser: keeps cookies, does not follow redirects by itself. */
    static final class Browser {
        final CookieManager cookies = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).followRedirects(HttpClient.Redirect.NEVER).build();

        Response send(String method, String url, String body, String... headers) throws Exception {
            var builder = HttpRequest.newBuilder(URI.create(url))
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            if (body != null) {
                builder.header("Content-Type", "application/json");
            }
            for (int i = 0; i < headers.length; i += 2) {
                builder.header(headers[i], headers[i + 1]);
            }
            HttpResponse<String> res = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(res.statusCode(), res.body(), res);
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name))
                    .map(HttpCookie::getValue).findFirst().orElse(null);
        }
    }

    String url(String path) {
        return "http://localhost:" + environment.getProperty("local.server.port") + path;
    }

    /** Runs the authorization-code flow and returns a signed-in browser. */
    Browser signIn(String email, String name) throws Exception {
        provider.enqueueCallback(new DefaultOAuth2TokenCallback("company", email, "JWT", List.of("feature-intelligence"),
                Map.of("email", email, "name", name), 3600));
        Browser browser = new Browser();
        Response start = browser.send("GET", url("/oauth2/authorization/oidc"), null);
        assertThat(start.status()).isEqualTo(302);
        String authorize = start.raw().headers().firstValue("Location").orElseThrow();
        assertThat(authorize).startsWith(provider.issuerUrl("company").toString());

        Response atProvider = browser.send("GET", authorize, null);
        assertThat(atProvider.status()).isEqualTo(302);
        String callback = atProvider.raw().headers().firstValue("Location").orElseThrow();
        assertThat(callback).startsWith(url("/login/oauth2/code/oidc"));

        Response back = browser.send("GET", callback, null);
        assertThat(back.status()).isEqualTo(302);
        assertThat(back.raw().headers().firstValue("Location").orElseThrow()).isIn("/", url("/"));
        return browser;
    }

    static List<JsonNode> list(JsonNode node) {
        return StreamSupport.stream(node.spliterator(), false).toList();
    }

    @Test
    void apiIsClosedUntilSignedInButThePageAndSessionInfoAreNot() throws Exception {
        Browser anonymous = new Browser();
        Response session = anonymous.send("GET", url("/api/v1/session"), null);
        assertThat(session.status()).isEqualTo(200);
        assertThat(session.json().get("login").asString()).isEqualTo("OIDC");
        assertThat(session.json().get("user").isNull()).isTrue();
        assertThat(session.json().get("loginUrl").asString()).isEqualTo("/oauth2/authorization/oidc");

        Response map = anonymous.send("GET", url("/api/v1/projects/fintrade/map"), null);
        assertThat(map.status()).isEqualTo(401);
        assertThat(map.json().get("detail").asString()).isEqualTo("Sign in first.");

        assertThat(anonymous.send("GET", url("/api/v1/harness/fi-hook.py"), null).status()).isEqualTo(200);
    }

    @Test
    void signedInPersonIsLinkedToTheirCommitsAndActsAsThemselves() throws Exception {
        Browser zhang = signIn("Zhang.Wei@demo.local", "张伟");
        Response session = zhang.send("GET", url("/api/v1/session"), null);
        assertThat(session.json().get("user").get("email").asString()).isEqualTo("zhang.wei@demo.local");
        assertThat(session.json().get("user").get("name").asString()).isEqualTo("张伟");

        Response me = zhang.send("GET", url("/api/v1/projects/fintrade/me"), null);
        assertThat(me.status()).isEqualTo(200);
        long myId = me.json().get("id").asLong();
        assertThat(zhang.send("GET", url("/api/v1/projects/fintrade/map"), null).status()).isEqualTo(200);

        List<JsonNode> mine = list(zhang.send("GET", url("/api/v1/projects/fintrade/notifications?recipient=" + myId), null).json());
        assertThat(mine).isNotEmpty();
        JsonNode n = mine.getFirst();
        String target = n.get("status").asString().equals("PENDING") ? "IN_PROGRESS" : "PENDING";
        String patch = "{\"status\":\"" + target + "\",\"actorPersonId\":999999}";
        String path = url("/api/v1/notifications/" + n.get("id").asLong());

        // The session cookie alone is not enough to change something: the page must echo the CSRF cookie.
        assertThat(zhang.send("PATCH", path, patch).status()).isEqualTo(403);
        Response moved = zhang.send("PATCH", path, patch, "X-XSRF-TOKEN", zhang.cookie("XSRF-TOKEN"));
        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.json().get("status").asString()).isEqualTo(target);
        // The actor is the signed-in person, whatever the client claims.
        JsonNode last = list(zhang.send("GET", path + "/history", null).json()).getLast();
        assertThat(last.get("actorPerson").get("id").asLong()).isEqualTo(myId);

        // Someone else's notification cannot be handled.
        JsonNode other = list(zhang.send("GET", url("/api/v1/projects/fintrade/notifications"), null).json()).stream()
                .filter(x -> x.get("recipient").get("id").asLong() != myId).findFirst().orElseThrow();
        Response refused = zhang.send("PATCH", url("/api/v1/notifications/" + other.get("id").asLong()),
                "{\"status\":\"PENDING\"}", "X-XSRF-TOKEN", zhang.cookie("XSRF-TOKEN"));
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.json().get("detail").asString()).isEqualTo("只能处理发给自己的通知");

        // The page signs out with fetch and is told where to go: the provider's sign-out page, then back home.
        Response logout = zhang.send("POST", url("/logout"), null, "X-XSRF-TOKEN", zhang.cookie("XSRF-TOKEN"),
                "Accept", "application/json");
        assertThat(logout.status()).isEqualTo(200);
        assertThat(logout.json().get("redirect").asString()).startsWith(provider.issuerUrl("company").toString())
                .contains("post_logout_redirect_uri");
        assertThat(zhang.send("GET", url("/api/v1/projects/fintrade/map"), null).status()).isEqualTo(401);
    }

    @Test
    void aSignedInPersonSeesOnlyTheirOwnAiSessionsAndSetsOnlyTheirOwnContact() throws Exception {
        Browser zhang = signIn("zhang.wei@demo.local", "张伟");
        long myId = zhang.send("GET", url("/api/v1/projects/fintrade/me"), null).json().get("id").asLong();
        Response mine = zhang.send("GET", url("/api/v1/projects/fintrade/harness/sessions"), null);
        assertThat(mine.status()).isEqualTo(200);
        assertThat(list(mine.json())).allMatch(s -> s.get("personId").asLong() == myId);
        Response others = zhang.send("GET", url("/api/v1/projects/fintrade/harness/sessions?person=" + (myId + 1)), null);
        assertThat(others.status()).isEqualTo(403);

        String csrf = zhang.cookie("XSRF-TOKEN");
        Response set = zhang.send("PUT", url("/api/v1/projects/fintrade/people/" + myId + "/contact"),
                "{\"chatHandle\":\"zhangwei\"}", "X-XSRF-TOKEN", csrf);
        assertThat(set.status()).isEqualTo(200);
        Response refused = zhang.send("PUT", url("/api/v1/projects/fintrade/people/" + (myId + 1) + "/contact"),
                "{\"chatHandle\":\"someone\"}", "X-XSRF-TOKEN", csrf);
        assertThat(refused.status()).isEqualTo(403);
    }

    @Test
    void aSignedInPersonMakesTheirOwnTokenAndTheirAiToolActsAsThem() throws Exception {
        Browser zhao = signIn("zhao.lei@demo.local", "赵磊");
        String csrf = zhao.cookie("XSRF-TOKEN");
        Response created = zhao.send("POST", url("/api/v1/me/tokens"), "{}", "X-XSRF-TOKEN", csrf);
        assertThat(created.status()).isEqualTo(201);
        String token = created.json().get("token").asString();
        long id = created.json().get("info").get("id").asLong();
        assertThat(created.json().get("info").get("ownerEmail").asString()).isEqualTo("zhao.lei@demo.local");
        assertThat(list(zhao.send("GET", url("/api/v1/me/tokens"), null).json()))
                .extracting(t -> t.get("id").asLong()).contains(id);

        // From the laptop: whatever git email is sent, the token speaks for zhao.
        Browser laptop = new Browser();
        Response impacts = laptop.send("POST", url("/api/v1/harness/impacts"),
                "{\"project\":\"fintrade\",\"userEmail\":\"zhang.wei@demo.local\"}", "Authorization", "Bearer " + token);
        assertThat(impacts.status()).isEqualTo(200);
        assertThat(impacts.json().get("text").asString()).startsWith("赵磊");

        // Someone else cannot revoke it; zhao can.
        Browser zhang = signIn("zhang.wei@demo.local", "张伟");
        assertThat(zhang.send("DELETE", url("/api/v1/me/tokens/" + id), null, "X-XSRF-TOKEN", zhang.cookie("XSRF-TOKEN")).status())
                .isEqualTo(404);
        assertThat(zhao.send("DELETE", url("/api/v1/me/tokens/" + id), null, "X-XSRF-TOKEN", csrf).status()).isEqualTo(200);
        assertThat(laptop.send("POST", url("/api/v1/harness/impacts"), "{\"project\":\"fintrade\"}",
                "Authorization", "Bearer " + token).status()).isEqualTo(401);
    }

    @Test
    void someoneWithoutCommitsCanSignInButIsNotAnyoneInTheProject() throws Exception {
        Browser guest = signIn("new.hire@demo.local", "新同事");
        assertThat(guest.send("GET", url("/api/v1/projects/fintrade/map"), null).status()).isEqualTo(200);
        Response me = guest.send("GET", url("/api/v1/projects/fintrade/me"), null);
        assertThat(me.status()).isEqualTo(404);
        long someone = list(guest.send("GET", url("/api/v1/projects/fintrade/notifications"), null).json()).getFirst().get("id").asLong();
        Response refused = guest.send("PATCH", url("/api/v1/notifications/" + someone), "{\"status\":\"PENDING\"}",
                "X-XSRF-TOKEN", guest.cookie("XSRF-TOKEN"));
        assertThat(refused.status()).isEqualTo(403);

        Response logout = guest.send("POST", url("/logout"), null, "X-XSRF-TOKEN", guest.cookie("XSRF-TOKEN"));
        assertThat(logout.status()).isEqualTo(302);
        assertThat(guest.send("GET", url("/api/v1/projects/fintrade/me"), null).status()).isEqualTo(401);
    }

    @Test
    void githubWebhooksAreAcceptedWithAValidSignatureOnly() throws Exception {
        Browser github = new Browser();
        String body = "{\"zen\":\"Keep it logically awesome.\",\"hook_id\":1}";
        String signature = GithubSignature.sign(WEBHOOK_SECRET, body.getBytes(StandardCharsets.UTF_8));
        Response ping = github.send("POST", url("/api/v1/webhooks/git"), body,
                "X-GitHub-Event", "ping", "X-Hub-Signature-256", signature);
        assertThat(ping.status()).isEqualTo(200);
        assertThat(ping.json().get("scanned").isEmpty()).isTrue();

        Response forged = github.send("POST", url("/api/v1/webhooks/git"), body,
                "X-GitHub-Event", "ping", "X-Hub-Signature-256", GithubSignature.sign("wrong", body.getBytes(StandardCharsets.UTF_8)));
        assertThat(forged.status()).isEqualTo(401);
        // Signed body, tampered afterwards.
        Response tampered = github.send("POST", url("/api/v1/webhooks/git"), body.replace("awesome", "evil"),
                "X-GitHub-Event", "ping", "X-Hub-Signature-256", signature);
        assertThat(tampered.status()).isEqualTo(401);
        // Neither a signature nor a token.
        assertThat(github.send("POST", url("/api/v1/webhooks/git"), body, "X-GitHub-Event", "ping").status()).isEqualTo(401);
    }
}
