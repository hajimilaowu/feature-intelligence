package io.featureintel.people;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * How to reach a person directly.
 *
 * @param chatName   the team's work chat, e.g. 企业微信
 * @param chatHandle their handle there, if they set one
 * @param chatUrl    a link that opens a direct chat, when the server knows how to build one
 */
public record Contact(String email, String chatName, String chatHandle, String chatUrl) {

    static Contact of(Person p, ContactProperties properties) {
        String url = null;
        String template = properties.chatUrlTemplate();
        if (template != null) {
            boolean needsHandle = template.contains("{handle}");
            if (!needsHandle || p.chatHandle() != null) {
                url = template.replace("{handle}", p.chatHandle() == null ? "" : encode(p.chatHandle()))
                        .replace("{email}", p.primaryEmail() == null ? "" : encode(p.primaryEmail()));
            }
        }
        return new Contact(p.primaryEmail(), properties.chatName(), p.chatHandle(), url);
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
