package io.featureintel.featuremap;

import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.BranchKind;
import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Source;

import java.util.List;
import java.util.Map;

/** Read model for the "project feature map" page. */
public record FeatureMapView(ProjectInfo project, Stats stats, List<Domain> domains, List<ModuleCard> modules,
                             List<PersonRef> people) {

    public record ProjectInfo(String key, String name, String description) {
    }

    public record Stats(int repositories, int activeBranches, int features, int draftFeatures, int modules, int people,
                        int unconfirmedOwners) {
    }

    public record Domain(Long id, String name, List<FeatureCard> features) {
    }

    public record PersonRef(long id, String name, String email) {
    }

    public record OwnerRef(PersonRef person, Source source, Confirmation confirmation) {
    }

    public record BranchRef(String repository, String name, BranchKind kind, int exclusiveCommits, boolean deleted) {
    }

    /**
     * @param domainHint set when the feature has no business domain and was placed in one because it shares modules or
     *                   dependencies with that domain's features; says which, so a person can confirm or fix it
     */
    public record FeatureCard(String key, String name, String description, FeatureStatus status, Confirmation confirmation,
                              OwnerRef owner, List<BranchRef> branches, List<String> modules,
                              List<String> dependsOn, List<String> dependedBy, String domainHint) {

        /** Same card placed in a domain it was not assigned to, with the reason it was put there. */
        FeatureCard inferred(String hint) {
            return new FeatureCard(key, name, description, status, confirmation, owner, branches, modules, dependsOn, dependedBy, hint);
        }
    }

    public record OwnershipRef(long ownershipId, PersonRef person, double score, Source source, Confirmation confirmation,
                               Map<String, Object> evidence) {
    }

    public record ModuleCard(long id, String repository, String path, String name, OwnershipRef maintainer,
                             List<OwnershipRef> codeowners, OwnershipRef recentModifier, OwnershipRef reviewer,
                             List<OwnershipRef> contributors, List<OwnershipRef> rejected, List<String> features) {
    }
}
