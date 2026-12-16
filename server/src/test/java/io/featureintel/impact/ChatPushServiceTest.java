package io.featureintel.impact;

import com.sun.net.httpserver.HttpServer;
import io.featureintel.people.Person;
import io.featureintel.shared.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatPushServiceTest {

    HttpServer server;
    final List<String> bodies = new CopyOnWriteArrayList<>();
    final List<String> queries = new CopyOnWriteArrayList<>();
    volatile String answer = "{\"code\":0}";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            queries.add(String.valueOf(exchange.getRequestURI().getQuery()));
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    }

    ChatPushService push(String type, String secret) {
        return new ChatPushService(new NotifyProperties(url(), type, secret, "https://fi.example.com/"), null, null);
    }

    static Views.NotificationView notification() {
        Views.ChangeView change = new Views.ChangeView(1, "MERGE", "ACTIVE", "svc", "develop", "abcdef1234567",
                "FT-002 rounding", "feature/FT-002-x", new Views.PersonRef(3, "carol", "carol@test.local"),
                Instant.now(), "FT-002", "Rounding", List.of("cashflow"), 1, 1, 0, null, null, null, Map.of());
        ImpactReason reason = new ImpactReason("BRANCH_OVERLAP", "FT-011", null, List.of("cashflow"),
                List.of("cashflow/src/A.java"), "feature/FT-011-netting", "INFERRED", null);
        return new Views.NotificationView(7, NotificationStatus.PENDING, null, new Views.PersonRef(5, "erin", "erin@test.local"),
                List.of(reason), change, null, Instant.now(), Instant.now(), 0);
    }

    @Test
    void messageNamesTheRecipientTheChangeAndWhy() {
        String text = push("feishu", null).message(notification(),
                new Person(5, 1, "erin", "erin@test.local", List.of("erin@test.local"), "erin.w"));
        assertThat(text)
                .contains("erin @erin.w")
                .contains("「FT-002 rounding」合入 `svc:develop`（abcdef1）")
                .contains("作者 carol")
                .contains("你的分支改了同一模块（FT-011）：模块 cashflow")
                .contains("https://fi.example.com/?tab=notifications");
    }

    @Test
    void feishuGetsATextMessageWithSignature() throws Exception {
        push("feishu", "s3cret").send("hello");
        Map<String, Object> body = Json.readMap(bodies.getFirst());
        assertThat(body.get("msg_type")).isEqualTo("text");
        assertThat(body.get("content")).isEqualTo(Map.of("text", "hello"));
        long ts = Long.parseLong((String) body.get("timestamp"));
        assertThat(body.get("sign")).isEqualTo(ChatPushService.feishuSign(ts, "s3cret"));
    }

    @Test
    void wecomDingtalkAndSlackGetTheirOwnShapes() throws Exception {
        push("wecom", null).send("a");
        push("dingtalk", "k").send("b");
        answer = "ok";
        push("slack", null).send("c");
        assertThat(Json.readMap(bodies.get(0))).isEqualTo(Map.of("msgtype", "text", "text", Map.of("content", "a")));
        assertThat(Json.readMap(bodies.get(1))).isEqualTo(Map.of("msgtype", "text", "text", Map.of("content", "b")));
        assertThat(queries.get(1)).startsWith("timestamp=").contains("&sign=");
        assertThat(Json.readMap(bodies.get(2))).isEqualTo(Map.of("text", "c"));
    }

    @Test
    void aRefusalInTheAnswerBodyIsAnError() {
        answer = "{\"errcode\":93000,\"errmsg\":\"invalid webhook url\"}";
        assertThatThrownBy(() -> push("wecom", null).send("x")).hasMessageContaining("93000");
    }

    @Test
    void typeIsGuessedFromTheHost() {
        assertThat(new NotifyProperties("https://open.feishu.cn/open-apis/bot/v2/hook/x", null, null, null).type())
                .isEqualTo(NotifyProperties.Type.FEISHU);
        assertThat(new NotifyProperties("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=x", null, null, null).type())
                .isEqualTo(NotifyProperties.Type.WECOM);
        assertThat(new NotifyProperties("https://oapi.dingtalk.com/robot/send?access_token=x", null, null, null).type())
                .isEqualTo(NotifyProperties.Type.DINGTALK);
        assertThat(new NotifyProperties("https://hooks.slack.com/services/x", null, null, null).type())
                .isEqualTo(NotifyProperties.Type.SLACK);
        assertThat(new NotifyProperties("https://chat.internal/hook", null, null, null).type())
                .isEqualTo(NotifyProperties.Type.GENERIC);
        assertThat(new NotifyProperties(" ", null, null, null).enabled()).isFalse();
    }
}
