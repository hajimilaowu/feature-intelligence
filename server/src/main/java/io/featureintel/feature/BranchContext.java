package io.featureintel.feature;

import io.featureintel.git.BranchKind;

/**
 * What a developer tool (AI harness, CLI) needs to know about "where am I": the feature behind the
 * current branch, and whether work on it is still personal or already shared with the project.
 */
public record BranchContext(String project, String repository, String branch, BranchKind kind, String featureKey,
                            Stage stage, boolean scanned, FeatureDetail feature) {

    public enum Stage {
        /** Work on a personal branch: only the feature owner is informed about it. */
        PERSONAL,
        /** Code on main / integration / release branches: visible to and can affect everyone. */
        SHARED
    }
}
