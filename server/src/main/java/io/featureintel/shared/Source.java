package io.featureintel.shared;

/** Where a piece of data came from (HARNESS = reported by an AI coding tool hook). Stored on every inferred or user-entered record. */
public enum Source {
    MANUAL,
    GIT,
    BRANCH_NAME,
    COMMIT_HISTORY,
    /** A ticket or feature key written in commit messages on the shared branch ("HR-42 岗位导出"). */
    COMMIT_MESSAGE,
    CODEOWNERS,
    REVIEW_TRAILER,
    DEMO_SEED,
    HARNESS
}
