package io.featureintel.progress;

import java.time.Instant;

/**
 * A recorded change to what a feature must do.
 *
 * @param requestedBy who asked for the change (product manager, customer, tester ...), as the developer said it
 * @param status      ACTIVE, or RETRACTED when it was recorded by mistake (retractNote says why)
 */
public record RequirementChange(long id, long projectId, long featureId, String featureKey, String featureName,
                                String summary, String reason, String requestedBy, String requirementVersion,
                                Long recordedByPersonId, String recordedByName, String source, String tool,
                                String status, String retractNote, Instant createdAt, long version) {
}
