package io.featureintel.impact;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.util.Locale;

/**
 * Optional push of new notifications to a team chat bot, so people learn about an impact without opening the web page.
 *
 * @param webhookUrl  incoming-webhook address of a Feishu/Lark, WeCom (企业微信), DingTalk or Slack bot, or any URL
 *                    that accepts a JSON POST. Empty: no push.
 * @param webhookType feishu, wecom, dingtalk, slack or generic; empty: guessed from the URL's host
 * @param secret      signing secret of a Feishu or DingTalk bot that has "signature verification" turned on
 * @param publicUrl   address people open the web page at, for the link in the message (e.g. https://fi.example.com)
 */
@ConfigurationProperties("fi.notify")
public record NotifyProperties(String webhookUrl, String webhookType, String secret, String publicUrl) {

    public enum Type { FEISHU, WECOM, DINGTALK, SLACK, GENERIC }

    public NotifyProperties {
        webhookUrl = blankToNull(webhookUrl);
        webhookType = blankToNull(webhookType);
        secret = blankToNull(secret);
        publicUrl = blankToNull(publicUrl);
        if (publicUrl != null && publicUrl.endsWith("/")) {
            publicUrl = publicUrl.substring(0, publicUrl.length() - 1);
        }
    }

    public boolean enabled() {
        return webhookUrl != null;
    }

    public Type type() {
        if (webhookType != null) {
            return Type.valueOf(webhookType.trim().toUpperCase(Locale.ROOT));
        }
        String host = webhookUrl == null ? "" : String.valueOf(URI.create(webhookUrl).getHost()).toLowerCase(Locale.ROOT);
        if (host.endsWith("feishu.cn") || host.endsWith("larksuite.com")) {
            return Type.FEISHU;
        }
        if (host.equals("qyapi.weixin.qq.com")) {
            return Type.WECOM;
        }
        if (host.equals("oapi.dingtalk.com")) {
            return Type.DINGTALK;
        }
        if (host.equals("hooks.slack.com")) {
            return Type.SLACK;
        }
        return Type.GENERIC;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
