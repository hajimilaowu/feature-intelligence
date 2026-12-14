package io.featureintel.git;

public enum BranchKind {
    /** main / master: released code. */
    MAIN,
    /** Shared integration branch (develop by default, configurable per repository). */
    INTEGRATION,
    /** Personal feature work: feature/FT-001-..., bugfix/..., hotfix/... */
    FEATURE,
    RELEASE,
    OTHER;

    /** Branches whose changes are visible to the whole project. */
    public boolean isShared() {
        return this == MAIN || this == INTEGRATION || this == RELEASE;
    }
}
