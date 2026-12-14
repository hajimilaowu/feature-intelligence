package io.featureintel.knowledge;

import java.util.List;

/**
 * The lookup answer as plain text, for the command line and for AI coding tools (MCP, slash commands). The first line
 * is who to message; the rest is the evidence, short enough to read in a terminal.
 */
public final class LookupText {

    private LookupText() {
    }

    public static String render(LookupResult r) {
        StringBuilder out = new StringBuilder();
        if (r.contacts().isEmpty() && r.targets().isEmpty()) {
            r.hints().forEach(h -> out.append(h).append('\n'));
            return out.toString().strip();
        }
        List<LookupResult.Contact> contacts = r.contacts();
        if (!contacts.isEmpty()) {
            LookupResult.Contact first = contacts.getFirst();
            out.append("找 ").append(first.name()).append("：").append(first.reason()).append('\n');
            out.append(reach(first));
            if (contacts.size() > 1) {
                LookupResult.Contact backup = contacts.get(1);
                out.append("备选 ").append(backup.name()).append("：").append(backup.reason()).append('\n');
                out.append(reach(backup));
            }
        } else if (r.answer() != null) {
            out.append(r.answer()).append('\n');
        }
        if (!r.targets().isEmpty()) {
            out.append("查到的是：").append(r.targets().getFirst().label()).append('\n');
        }
        for (LookupResult.FeatureInfo f : r.features()) {
            out.append("功能 ").append(f.key()).append(" ").append(f.name());
            if (f.description() != null && !f.description().isBlank()) {
                out.append("：").append(oneLine(f.description()));
            }
            out.append('\n');
        }
        for (String h : r.hints()) {
            out.append("· ").append(h).append('\n');
        }
        return out.toString().strip();
    }

    private static String reach(LookupResult.Contact c) {
        StringBuilder s = new StringBuilder("  ");
        if (c.chatHandle() != null) {
            s.append(c.chatName()).append("：").append(c.chatHandle()).append("  ");
        }
        if (c.email() != null) {
            s.append("邮箱：").append(c.email()).append("  ");
        }
        if (c.chatUrl() != null) {
            s.append("私信：").append(c.chatUrl());
        }
        String line = s.toString().stripTrailing();
        return line.isBlank() ? "" : line + "\n";
    }

    private static String oneLine(String text) {
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() > 120 ? flat.substring(0, 119) + "…" : flat;
    }
}
