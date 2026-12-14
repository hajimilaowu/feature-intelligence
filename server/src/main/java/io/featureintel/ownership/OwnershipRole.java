package io.featureintel.ownership;

public enum OwnershipRole {
    /** Person best placed to answer for the module (highest composite score, or confirmed by a human). */
    MAINTAINER,
    /** Other significant contributors, ranked by composite score. */
    CONTRIBUTOR,
    /** Named in CODEOWNERS for the module's path. */
    CODEOWNER,
    /** Author of the latest non-merge commit touching the module. */
    RECENT_MODIFIER,
    /** Reviews changes to the module (Reviewed-by trailers; PR reviews in a later phase). */
    REVIEWER
}
