package io.featureintel.git;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * @param workspace             directory where remote repositories are cloned
 * @param featureBranchPattern  regex with one capture group holding the feature key
 * @param mainBranches          names treated as MAIN
 * @param autoFetch             fetch origin of repositories registered by local path before each scan, into refs of our own
 * @param scanInterval          how often every repository is rescanned; zero or negative turns the scheduled scan off
 */
@ConfigurationProperties("fi.git")
public record GitProperties(Path workspace, String featureBranchPattern, List<String> mainBranches,
                            Duration scanInterval, boolean autoFetch) {

    public GitProperties {
        if (workspace == null) {
            workspace = Path.of(System.getProperty("java.io.tmpdir"), "feature-intelligence");
        }
        if (featureBranchPattern == null || featureBranchPattern.isBlank()) {
            featureBranchPattern = BranchClassifier.DEFAULT_FEATURE_PATTERN;
        }
        if (mainBranches == null || mainBranches.isEmpty()) {
            mainBranches = List.of("main", "master");
        }
        if (scanInterval == null) {
            scanInterval = Duration.ZERO;
        }
    }

    public boolean scheduledScanEnabled() {
        return scanInterval.isPositive();
    }
}
