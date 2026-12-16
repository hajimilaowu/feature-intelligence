package io.featureintel.timeline;

import java.time.Instant;
import java.util.List;

/**
 * @param stage  where the feature stands, derived from git and the progress notes
 * @param events newest first
 */
public record Timeline(String featureKey, String featureName, Stage stage, List<Event> events) {

    /**
     * @param code   NOT_STARTED, IN_DEVELOPMENT, PARTLY_INTEGRATED, INTEGRATED, RELEASED, DONE or ARCHIVED
     * @param detail one sentence with the evidence, e.g. "2 个分支还有 5 个提交未合入"
     */
    public record Stage(String code, String label, String detail, String blockers, int openImpacts,
                        Instant lastActivityAt) {
    }

    /**
     * @param kind   COMMIT, MERGE, PROGRESS, REQUIREMENT or IMPACT
     * @param status kind-specific state: a notification's status, REVERTED for a reverted merge, RETRACTED for a
     *               retracted requirement change
     * @param ref    id of the underlying record (progress entry, requirement change, notification, impact event) or a sha
     */
    public record Event(Instant at, String kind, String title, String detail, String person, String status, String ref) {
    }
}
