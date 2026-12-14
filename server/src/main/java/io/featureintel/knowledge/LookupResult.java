package io.featureintel.knowledge;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Answer to a free-text lookup such as "谁负责 TradeLedgerService" or "最近谁改了 limit": what the question matched,
 * and the evidence behind each answer. Every item says where it came from; nothing is generated text.
 */
public record LookupResult(String query, Intent intent, String answer, List<Target> targets, List<Owner> owners,
                           List<RecentChange> recentChanges, List<Dependent> dependents, List<String> hints) {

    public enum Intent {
        /** Who to ask: maintainers, CODEOWNERS, feature owners. */
        OWNER,
        /** Who changed it lately. */
        RECENT,
        /** Which features depend on it or use it. */
        DEPENDENTS,
        /** No question word: all of the above. */
        OVERVIEW
    }

    public enum TargetKind {FEATURE, MODULE, FILE}

    /**
     * @param modules qualified module names ({@code repository:path}) the target covers
     */
    public record Target(TargetKind kind, String label, String featureKey, String repository, String path,
                         List<String> modules) {
    }

    /**
     * @param module   qualified module name, or null for a feature owner
     * @param role     FEATURE_OWNER, or an ownership role (MAINTAINER, CODEOWNER, CONTRIBUTOR, RECENT_MODIFIER)
     * @param evidence the same evidence the feature map shows (commits, reviews, CODEOWNERS line, score parts)
     */
    public record Owner(String target, String module, long personId, String name, String email, String role,
                        Double score, String confirmation, Map<String, Object> evidence) {
    }

    public record RecentChange(String target, String repository, String path, String sha, String authorName,
                               String authorEmail, Long personId, Instant committedAt, String title) {
    }

    /**
     * @param relation DEPENDS_ON_TARGET (the feature declares a dependency on the target), USES_MODULE (it is linked
     *                 to one of the target's modules) or TARGET_DEPENDS_ON (the target feature depends on it)
     */
    public record Dependent(String target, String featureKey, String featureName, String ownerName, String relation,
                            String via, String confirmation) {
    }
}
