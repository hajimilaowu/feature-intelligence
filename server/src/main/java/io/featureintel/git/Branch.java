package io.featureintel.git;

import java.time.Instant;

public record Branch(long id, long repositoryId, String repositoryName, String name, BranchKind kind, String headSha,
                     String featureKey, Instant lastCommitAt, boolean deleted, int exclusiveCommits) {
}
