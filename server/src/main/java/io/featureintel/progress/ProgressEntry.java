package io.featureintel.progress;

import java.time.Instant;

/** One progress note written at the end of a piece of work. */
public record ProgressEntry(long id, String featureKey, String featureName, Long personId, String personName,
                            String repository, String branch, String tool, String summary, String nextSteps,
                            String blockers, String decisions, Instant createdAt) {
}
