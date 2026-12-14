package io.featureintel.git;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies branch names and extracts feature keys. Pure and stateless apart from configuration.
 */
public final class BranchClassifier {

    /** feature/FT-002-cashflow, feat/FT-2, bugfix/FT-009-x, hotfix/ABC-12_y (case-insensitive prefix). */
    public static final String DEFAULT_FEATURE_PATTERN =
            "^(?:feature|feat|bugfix|hotfix)/([A-Za-z][A-Za-z0-9]*-\\d+)(?:[-_/].*)?$";

    private final Pattern featurePattern;
    private final List<String> mainBranches;

    public BranchClassifier(String featurePattern, List<String> mainBranches) {
        this.featurePattern = Pattern.compile(featurePattern, Pattern.CASE_INSENSITIVE);
        this.mainBranches = mainBranches;
    }

    public static BranchClassifier defaults() {
        return new BranchClassifier(DEFAULT_FEATURE_PATTERN, List.of("main", "master"));
    }

    public BranchKind classify(String branchName, Collection<String> integrationBranches) {
        if (mainBranches.contains(branchName)) {
            return BranchKind.MAIN;
        }
        if (integrationBranches.contains(branchName)) {
            return BranchKind.INTEGRATION;
        }
        if (branchName.startsWith("release/") || branchName.startsWith("release-")) {
            return BranchKind.RELEASE;
        }
        if (extractFeatureKey(branchName).isPresent()) {
            return BranchKind.FEATURE;
        }
        return BranchKind.OTHER;
    }

    /** Returns the normalised (upper-case) feature key, e.g. {@code FT-002}. */
    public Optional<String> extractFeatureKey(String branchName) {
        Matcher m = featurePattern.matcher(branchName);
        if (!m.matches() || m.groupCount() < 1) {
            return Optional.empty();
        }
        return Optional.of(m.group(1).toUpperCase(Locale.ROOT));
    }

    /** Human-readable name guessed from the branch slug: feature/FT-002-cashflow-rounding → "cashflow rounding". */
    public static String nameFromBranch(String branchName, String featureKey) {
        String last = branchName.substring(branchName.indexOf('/') + 1);
        int idx = last.toUpperCase(Locale.ROOT).indexOf(featureKey);
        String rest = idx >= 0 ? last.substring(idx + featureKey.length()) : last;
        rest = rest.replaceAll("^[-_/]+", "").replace('-', ' ').replace('_', ' ').trim();
        return rest.isEmpty() ? featureKey : rest;
    }
}
