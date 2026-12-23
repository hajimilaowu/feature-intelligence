package io.featureintel.git;

/** @param error why this repository could not be scanned; null when the scan succeeded */
public record ScanReport(long repositoryId, String repositoryName, String referenceBranch, int branches,
                         int deletedBranches, int newCommits, int modules, int codeownersRules, long durationMs,
                         String error) {

    static ScanReport failed(CodeRepository repo, String error) {
        return new ScanReport(repo.id(), repo.name(), repo.referenceBranch(), 0, 0, 0, 0, 0, 0, error);
    }
}
