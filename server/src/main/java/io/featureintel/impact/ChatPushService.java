package io.featureintel.impact;

import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.shared.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pushes each new notification to the team's chat bot, when one is configured, naming the recipient and their chat
 * handle. Runs after the notification is committed and off the scanning thread; a failed push is only logged, the
 * notification itself is never lost.
 */
@Service
class ChatPushService {

    private static final Logger log = LoggerFactory.getLogger(ChatPushService.class);

    private final NotifyProperties properties;
    private final NotificationService notifications;
    private final PersonService people;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    ChatPushService(NotifyProperties properties, NotificationService notifications, PersonService people) {
        this.properties = properties;
        this.notifications = notifications;
        this.people = people;
        if (properties.enabled()) {
            log.info("New notifications are pushed to a {} chat bot", properties.type());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(NotificationCreated event) {
        if (!properties.enabled()) {
            return;
        }
        executor.execute(() -> {
            try {
                send(message(notifications.get(event.notificationId()), people.get(event.recipientPersonId())));
            } catch (Exception e) {
                log.warn("Could not push notification {} to the chat bot: {}", event.notificationId(), e.toString());
            }
        });
    }

    String message(Views.NotificationView n, Person recipient) {
        StringBuilder s = new StringBuilder();
        s.append("【需要跟进的上游变更】").append(recipient.displayName());
        if (recipient.chatHandle() != null) {
            s.append(" @").append(recipient.chatHandle());
        }
        s.append("\n").append(ImpactText.headline(n)).append("\n");
        ImpactText.reasons(n).forEach(r -> s.append("· ").append(r).append("\n"));
        s.append("在 AI 编程工具里问「我有哪些要跟进的影响」即可处理");
        if (properties.publicUrl() != null) {
            s.append("，或打开 ").append(properties.publicUrl()).append("/?tab=notifications");
        }
        return s.toString();
    }

    void send(String text) throws Exception {
        NotifyProperties.Type type = properties.type();
        String url = properties.webhookUrl();
        Map<String, Object> body = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        switch (type) {
            case FEISHU -> {
                if (properties.secret() != null) {
                    long seconds = now / 1000;
                    body.put("timestamp", String.valueOf(seconds));
                    body.put("sign", feishuSign(seconds, properties.secret()));
                }
                body.put("msg_type", "text");
                body.put("content", Map.of("text", text));
            }
            case WECOM, DINGTALK -> {
                if (type == NotifyProperties.Type.DINGTALK && properties.secret() != null) {
                    url += (url.contains("?") ? "&" : "?") + "timestamp=" + now + "&sign="
                            + URLEncoder.encode(dingtalkSign(now, properties.secret()), StandardCharsets.UTF_8);
                }
                body.put("msgtype", "text");
                body.put("text", Map.of("content", text));
            }
            case SLACK -> body.put("text", text);
            case GENERIC -> {
                body.put("text", text);
                body.put("source", "feature-intelligence");
            }
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " " + abbreviate(response.body()));
        }
        // Feishu, WeCom and DingTalk answer 200 with an error code in the body.
        if (type == NotifyProperties.Type.FEISHU || type == NotifyProperties.Type.WECOM || type == NotifyProperties.Type.DINGTALK) {
            Map<String, Object> answer = Json.readMap(response.body());
            for (String field : List.of("code", "errcode", "StatusCode")) {
                Object code = answer.get(field);
                if (code != null && !"0".equals(String.valueOf(code))) {
                    throw new IllegalStateException("chat bot refused the message: " + abbreviate(response.body()));
                }
            }
        }
    }

    /** Feishu: HmacSHA256 keyed with "timestamp\nsecret" over an empty message, Base64. */
    static String feishuSign(long seconds, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec((seconds + "\n" + secret).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(new byte[0]));
    }

    /** DingTalk: HmacSHA256 keyed with the secret over "timestamp\nsecret", Base64. */
    static String dingtalkSign(long millis, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal((millis + "\n" + secret).getBytes(StandardCharsets.UTF_8)));
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
