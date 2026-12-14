package io.featureintel.feature;

import io.featureintel.git.BranchKind;
import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Source;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record FeatureDetail(Feature feature, List<BranchLink> branches, List<ModuleLink> modules,
                            List<DependencyLink> dependsOn, List<DependencyLink> dependedBy, List<Baseline> baselines) {

    public record BranchLink(long id, long branchId, long repositoryId, String repositoryName, String branchName,
                             BranchKind kind, String headSha, boolean deleted, int exclusiveCommits,
                             Instant lastCommitAt, Source source, Confirmation confirmation) {
    }

    public record ModuleLink(long id, long moduleId, String repositoryName, String path, String name,
                             Source source, Confirmation confirmation, Map<String, Object> evidence) {
    }

    public record DependencyLink(long id, String featureKey, String featureName, String description,
                                 Source source, Confirmation confirmation) {
    }

    public record Baseline(long id, Instant capturedAt, String requirementVersion, String designVersion,
                           List<Map<String, Object>> branchHeads, List<String> dependencyKeys, String note) {
    }
}
