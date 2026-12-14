package io.featureintel.harness;

import java.time.Instant;
import java.util.List;

/** An AI coding session as shown in the UI: where it ran and what it touched, never what was said. */
public record SessionView(long id, String tool, String repository, String branch, String stage, String featureKey,
                          String featureName, Long personId, String personName, String model, Instant startedAt,
                          Instant lastEventAt, Instant endedAt, String endReason, int fileEdits, List<String> files,
                          List<String> modules) {
}
