package io.featureintel.feature;

public enum FeatureStatus {
    /** Discovered automatically (e.g. from a branch name) and not yet confirmed by a human. */
    DRAFT,
    ACTIVE,
    DONE,
    ARCHIVED
}
