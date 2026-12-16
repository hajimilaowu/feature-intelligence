package io.featureintel.impact;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Plain-text wording of notifications, shared by the AI session context, the AI tools and chat-bot pushes, so a
 * developer reads the same sentence wherever a notification reaches them.
 */
public final class ImpactText {

    private static final Map<String, String> REASONS = Map.of(
            "OWNS_CHANGED_FEATURE", "你负责这个 Feature",
            "DEPENDS_ON_CHANGED_FEATURE", "你的 Feature 依赖它",
            "SHARES_MODULE", "你的 Feature 用到同一模块",
            "MODULE_MAINTAINER", "你维护这个模块",
            "BRANCH_OVERLAP", "你的分支改了同一模块",
            "HANDLED_CHANGE_REVERTED", "你处理过的变更被回滚",
            "YOUR_CHANGE_REVERTED", "你的合入被回滚",
            "DEPENDS_ON_CHANGED_REQUIREMENT", "你的 Feature 依赖它",
            "OWNS_FEATURE_REQUIREMENT_CHANGED", "你负责这个 Feature");

    private static final int MAX_FILES = 3;

    private ImpactText() {
    }

    public static String status(NotificationStatus status) {
        return switch (status) {
            case PENDING -> "待处理";
            case IN_PROGRESS -> "处理中";
            case RESOLVED -> "已解决";
            case IGNORED -> "已忽略";
        };
    }

    public static String reason(String kind) {
        return REASONS.getOrDefault(kind, kind);
    }

    /** One line: what changed, where, and by whom. */
    public static String headline(Views.NotificationView n) {
        if (n.requirement() != null) {
            var r = n.requirement();
            StringBuilder s = new StringBuilder();
            s.append(r.featureKey()).append(" ").append(r.featureName()).append(" 的需求变了：「")
                    .append(oneLine(r.summary())).append("」");
            if (r.requirementVersion() != null) {
                s.append("（需求版本 ").append(r.requirementVersion()).append("）");
            }
            if (r.recordedByName() != null) {
                s.append("，").append(r.recordedByName()).append(" 记录");
            }
            if ("RETRACTED".equals(r.status())) {
                s.append("（这条记录已撤回）");
            }
            return s.toString();
        }
        Views.ChangeView c = n.change();
        if (c == null) {
            return "通知 #" + n.id();
        }
        StringBuilder s = new StringBuilder();
        s.append("「").append(oneLine(c.title())).append("」");
        s.append("合入 `").append(c.repository()).append(":").append(c.branch()).append("`");
        if (c.sha() != null) {
            s.append("（").append(c.sha(), 0, Math.min(7, c.sha().length())).append("）");
        }
        if (c.author() != null) {
            s.append("，作者 ").append(c.author().name());
        }
        if (c.featureKey() != null) {
            s.append("，属于 ").append(c.featureKey());
        }
        return s.toString();
    }

    /** Why it matters to the recipient, one line per reason, with the evidence. */
    public static List<String> reasons(Views.NotificationView n) {
        return n.reasons().stream().map(r -> {
            StringBuilder s = new StringBuilder(reason(r.kind()));
            if (r.featureKey() != null) {
                s.append("（").append(r.featureKey()).append(r.featureName() == null ? "" : " " + r.featureName()).append("）");
            }
            if (r.modules() != null && !r.modules().isEmpty()) {
                s.append("：模块 ").append(String.join("、", r.modules()));
            }
            if (r.branch() != null) {
                s.append("，你的分支 `").append(r.branch()).append("`");
            }
            if (r.files() != null && !r.files().isEmpty()) {
                s.append("，文件 ").append(String.join("、", r.files().stream().limit(MAX_FILES).map(f -> "`" + f + "`").toList()));
                if (r.files().size() > MAX_FILES) {
                    s.append(" 等");
                }
            }
            if (r.detail() != null && !r.detail().isBlank()) {
                s.append("。").append(oneLine(r.detail()));
            }
            return s.toString();
        }).toList();
    }

    /** A notification as a short Markdown block. */
    public static String block(Views.NotificationView n) {
        StringBuilder s = new StringBuilder();
        s.append("- #").append(n.id()).append(" [").append(status(n.status())).append("] ").append(headline(n)).append("\n");
        reasons(n).forEach(r -> s.append("  - ").append(r).append("\n"));
        Views.ChangeView c = n.change();
        if (c != null && c.ci() != null && c.ci().state() != null && c.ci().state() != CiState.UNKNOWN) {
            s.append("  - CI：").append(c.ci().state().name()).append("\n");
        }
        if (n.note() != null && !n.note().isBlank()) {
            s.append("  - 处理说明：").append(oneLine(n.note())).append("\n");
        }
        return s.toString();
    }

    static String oneLine(String s) {
        String flat = Objects.requireNonNullElse(s, "").replaceAll("\\s+", " ").trim();
        return flat.length() > 200 ? flat.substring(0, 199) + "…" : flat;
    }
}
