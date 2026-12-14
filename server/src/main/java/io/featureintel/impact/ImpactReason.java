package io.featureintel.impact;

import java.util.List;

/**
 * Why a person is notified about a change. Every reason carries its evidence so the recipient can judge it.
 *
 * @param kind        DEPENDS_ON_CHANGED_FEATURE, SHARES_MODULE, MODULE_MAINTAINER, BRANCH_OVERLAP, HANDLED_CHANGE_REVERTED or
 *                    YOUR_CHANGE_REVERTED
 * @param featureKey  the recipient's feature the reason is about, if any
 * @param modules     module paths involved
 * @param files       changed files in those modules (at most a handful)
 * @param branch      the recipient's branch (BRANCH_OVERLAP)
 * @param confirmation whether the link behind the reason was confirmed by a person or only inferred
 */
public record ImpactReason(String kind, String featureKey, String featureName, List<String> modules, List<String> files,
                           String branch, String confirmation, String detail) {
}
