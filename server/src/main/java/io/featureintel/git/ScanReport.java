package io.featureintel.git;

public record ScanReport(long repositoryId, String repositoryName, String referenceBranch, int branches,
                         int deletedBranches, int newCommits, int modules, int codeownersRules, long durationMs) {
}
