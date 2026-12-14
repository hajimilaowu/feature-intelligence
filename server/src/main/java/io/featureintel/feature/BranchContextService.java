package io.featureintel.feature;

import io.featureintel.git.*;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.NotFoundException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/** Resolves a (repository, branch) pair to its feature. Entry point for phase-2 harness adapters. */
@Service
public class BranchContextService {

    private final ProjectService projects;
    private final GitQueries git;
    private final FeatureService features;
    private final ScanService scans;

    BranchContextService(ProjectService projects, GitQueries git, FeatureService features, ScanService scans) {
        this.projects = projects;
        this.git = git;
        this.features = features;
        this.scans = scans;
    }

    public BranchContext resolve(String projectKey, String repository, String branchName) {
        Project project = projects.getByKey(projectKey);
        CodeRepository repo = git.findRepository(project.id(), repository)
                .orElseThrow(() -> new NotFoundException("Repository not registered: " + repository));
        Optional<Branch> branch = git.findBranch(repo.id(), branchName);

        BranchClassifier classifier = scans.classifier();
        List<String> integration = repo.integrationBranches();
        BranchKind kind = branch.map(Branch::kind).orElseGet(() -> classifier.classify(branchName, integration));
        String featureKey = branch.map(Branch::featureKey).orElseGet(() -> classifier.extractFeatureKey(branchName).orElse(null));

        FeatureDetail detail = featureKey == null ? null
                : features.find(project.id(), featureKey).map(features::detail).orElse(null);
        BranchContext.Stage stage = kind.isShared() ? BranchContext.Stage.SHARED : BranchContext.Stage.PERSONAL;
        return new BranchContext(project.key(), repo.name(), branchName, kind, featureKey, stage, branch.isPresent(), detail);
    }
}
