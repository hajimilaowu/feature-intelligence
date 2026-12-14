package io.featureintel.people;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How lookups point people at each other. Feature Intelligence sends no messages itself: it names the person and, when
 * configured, gives a link that opens a direct chat with them in the team's own work chat.
 *
 * @param chatName        what the team calls its work chat, e.g. 企业微信, 飞书, 钉钉, Slack, Teams
 * @param chatUrlTemplate link that opens a direct chat; {@code {handle}} is the person's chat handle and
 *                        {@code {email}} their email. Examples: {@code https://teams.microsoft.com/l/chat/0/0?users={email}},
 *                        {@code slack://user?team=T0000&id={handle}}. Empty: show the handle and email only.
 */
@ConfigurationProperties("fi.contact")
public record ContactProperties(String chatName, String chatUrlTemplate) {

    public ContactProperties {
        chatName = chatName == null || chatName.isBlank() ? "工作软件" : chatName.trim();
        chatUrlTemplate = chatUrlTemplate == null || chatUrlTemplate.isBlank() ? null : chatUrlTemplate.trim();
    }
}
