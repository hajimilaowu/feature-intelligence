package io.featureintel.ownership;

import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Source;

import java.time.Instant;
import java.util.Map;

public record ModuleOwnership(long id, long moduleId, long personId, OwnershipRole role, double score,
                              Map<String, Object> evidence, Source source, Confirmation confirmation,
                              Instant updatedAt, long version) {
}
