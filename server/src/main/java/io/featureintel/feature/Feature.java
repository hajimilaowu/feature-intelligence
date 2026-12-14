package io.featureintel.feature;

import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Source;

import java.time.Instant;

public record Feature(long id, long projectId, String key, String name, String description, Long domainId,
                      String domainName, FeatureStatus status, Long ownerPersonId, Source ownerSource,
                      Confirmation ownerConfirmation, String requirementVersion, String designVersion,
                      Source source, Confirmation confirmation, Instant createdAt, Instant updatedAt, long version) {
}
