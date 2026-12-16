package io.featureintel.progress;

/** Published inside the transaction that recorded a requirement change, so people affected by it can be told. */
public record RequirementChanged(long requirementChangeId, long projectId, long featureId, Long recordedByPersonId) {
}
