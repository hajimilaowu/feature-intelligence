package io.featureintel.shared;

/** Where a piece of data came from (HARNESS = reported by an AI coding tool hook). Stored on every inferred or user-entered record. */
public enum Source {
    MANUAL,
    GIT,
    BRANCH_NAME,
    COMMIT_HISTORY,
    CODEOWNERS,
    REVIEW_TRAILER,
    DEMO_SEED,
    HARNESS
}
