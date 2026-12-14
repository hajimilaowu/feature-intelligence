package io.featureintel.git;

/** Published after a repository scan has been persisted (same transaction, synchronous listeners). */
public record RepositoryScanned(long projectId, long repositoryId, int newCommits) {
}
