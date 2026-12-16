package io.featureintel.harness;

import io.featureintel.feature.BranchContext;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.git.BranchKind;

import java.util.List;
import java.util.Map;

/** Renders the text injected into an AI coding session at start. Kept short: agents cap injected context. */
final class ContextRenderer {

    static final int MAX_CHARS = 6000;
    static final int MAX_IMPACT_CHARS = 2500;
    private static final int MAX_ITEMS = 12;

    /** Resolved people and module maintainers the renderer needs, looked up by the caller. */
    record Lookups(String featureOwner, Map<Long, String> maintainerByModule, Map<String, String> ownerByFeatureKey) {
    }

    private ContextRenderer() {
    }

    private static String body(BranchContext ctx, List<String> integrationBranches, Lookups lookups) {
        StringBuilder out = new StringBuilder();
        out.append("## Feature Intelligence 上下文\n\n");
        String integration = String.join("、", integrationBranches);
        out.append("仓库 `").append(ctx.repository()).append("`，当前分支 `").append(ctx.branch()).append("`。\n");

        if (ctx.stage() == BranchContext.Stage.SHARED) {
            out.append("这是共享分支（").append(kindLabel(ctx.kind())).append("），提交会影响项目里的所有人。")
                    .append("如果要开发新功能，建议先建个人分支，例如 `feature/FT-123-简短说明`。\n");
            return out.toString();
        }

        out.append("这是个人分支：在合入集成分支（").append(integration)
                .append("）之前，改动只影响开发者自己，不会通知其他人。\n");

        FeatureDetail detail = ctx.feature();
        if (detail == null) {
            if (ctx.featureKey() != null) {
                out.append("\n分支名指向 Feature `").append(ctx.featureKey())
                        .append("`，但系统里还没有这个 Feature。把分支推送到远程后，下次扫描会自动建一个草稿，这次会话也会关联上去。\n");
            } else {
                out.append("\n当前分支还没有关联 Feature。把分支命名为 `feature/<编号>-<说明>`（例如 `feature/FT-123-limit-check`），")
                        .append("系统就能自动关联功能地图。\n");
            }
            return out.toString();
        }

        var f = detail.feature();
        out.append("\n### 当前 Feature：").append(f.key()).append(" ").append(f.name()).append("\n");
        out.append("- 状态：").append(statusLabel(f.status().name()));
        if (f.confirmation().name().equals("INFERRED")) {
            out.append("（系统根据分支名自动发现，尚未人工确认）");
        }
        out.append("\n");
        if (f.domainName() != null) {
            out.append("- 业务域：").append(f.domainName()).append("\n");
        }
        if (lookups.featureOwner() != null) {
            out.append("- 负责人：").append(lookups.featureOwner())
                    .append(f.ownerConfirmation() != null && f.ownerConfirmation().name().equals("INFERRED") ? "（推断）" : "")
                    .append("\n");
        }
        if (f.requirementVersion() != null || f.designVersion() != null) {
            out.append("- 需求版本：").append(nvl(f.requirementVersion())).append("；设计版本：").append(nvl(f.designVersion())).append("\n");
        }
        if (f.description() != null && !f.description().isBlank()) {
            out.append("- 说明：").append(oneLine(f.description())).append("\n");
        }

        List<FeatureDetail.BranchLink> branches = detail.branches().stream().filter(b -> !b.deleted()).toList();
        if (branches.size() > 1) {
            out.append("\n这个 Feature 的其他分支（可能在其他仓库，需要一起修改）：\n");
            branches.stream()
                    .filter(b -> !(b.repositoryName().equals(ctx.repository()) && b.branchName().equals(ctx.branch())))
                    .limit(MAX_ITEMS)
                    .forEach(b -> out.append("- `").append(b.repositoryName()).append(":").append(b.branchName())
                            .append("`，").append(b.exclusiveCommits()).append(" 个提交未合入\n"));
        }

        List<FeatureDetail.ModuleLink> modules = detail.modules().stream()
                .filter(m -> !m.confirmation().name().equals("REJECTED")).toList();
        if (!modules.isEmpty()) {
            out.append("\n涉及的模块和维护人（改动他们的模块前可以先确认设计）：\n");
            modules.stream().limit(MAX_ITEMS).forEach(m -> {
                out.append("- `").append(m.repositoryName()).append("/").append(m.path()).append("`");
                String maintainer = lookups.maintainerByModule().get(m.moduleId());
                if (maintainer != null) {
                    out.append("：").append(maintainer);
                }
                out.append("\n");
            });
        }

        if (!detail.dependsOn().isEmpty()) {
            out.append("\n依赖的 Feature：\n");
            detail.dependsOn().stream().limit(MAX_ITEMS).forEach(d -> out.append("- ").append(d.featureKey()).append(" ")
                    .append(d.featureName()).append(owner(lookups, d.featureKey()))
                    .append(d.description() == null ? "" : "：" + oneLine(d.description())).append("\n"));
        }
        if (!detail.dependedBy().isEmpty()) {
            out.append("\n依赖当前 Feature 的其他 Feature（修改对外接口、数据结构或业务规则时，请先提醒开发者通知这些负责人）：\n");
            detail.dependedBy().stream().limit(MAX_ITEMS).forEach(d -> out.append("- ").append(d.featureKey()).append(" ")
                    .append(d.featureName()).append(owner(lookups, d.featureKey())).append("\n"));
        }
        return out.toString();
    }

    private static String owner(Lookups lookups, String featureKey) {
        String name = lookups.ownerByFeatureKey().get(featureKey);
        return name == null ? "" : "（负责人 " + name + "）";
    }

    static String render(BranchContext ctx, List<String> integrationBranches, Lookups lookups) {
        return render(ctx, integrationBranches, lookups, "");
    }

    /**
     * The feature context followed by the developer's open impact notifications. The notifications are what the
     * developer must act on, so they always fit: the feature context is shortened first.
     */
    static String render(BranchContext ctx, List<String> integrationBranches, Lookups lookups, String impacts) {
        String tail = impacts == null || impacts.isBlank() ? "" : "\n" + cap(impacts, MAX_IMPACT_CHARS);
        return cap(body(ctx, integrationBranches, lookups), MAX_CHARS - tail.length()) + tail;
    }

    private static String cap(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static String oneLine(String s) {
        String flat = s.replaceAll("\\s+", " ").trim();
        return flat.length() > 300 ? flat.substring(0, 299) + "…" : flat;
    }

    private static String nvl(String s) {
        return s == null ? "未填写" : s;
    }

    private static String statusLabel(String status) {
        return switch (status) {
            case "DRAFT" -> "草稿";
            case "ACTIVE" -> "进行中";
            case "DONE" -> "已完成";
            case "ARCHIVED" -> "已归档";
            default -> status;
        };
    }

    private static String kindLabel(BranchKind kind) {
        return switch (kind) {
            case MAIN -> "主分支";
            case INTEGRATION -> "集成分支";
            case RELEASE -> "发布分支";
            default -> "共享分支";
        };
    }
}
