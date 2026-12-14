package io.featureintel.git;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BranchClassifierTest {

    private final BranchClassifier classifier = BranchClassifier.defaults();

    @ParameterizedTest
    @CsvSource({
            "main, MAIN",
            "master, MAIN",
            "develop, INTEGRATION",
            "release/2026.11, RELEASE",
            "feature/FT-002-cashflow, FEATURE",
            "feat/ft-12, FEATURE",
            "bugfix/FT-009-swift-mt300-format, FEATURE",
            "hotfix/PAY-7_fix, FEATURE",
            "experiment/perf-tuning, OTHER",
            "feature/no-key-here, OTHER"
    })
    void classifies(String branch, BranchKind expected) {
        assertThat(classifier.classify(branch, List.of("develop"))).isEqualTo(expected);
    }

    @Test
    void integrationBranchesAreConfigurablePerRepository() {
        assertThat(classifier.classify("integration", List.of("integration"))).isEqualTo(BranchKind.INTEGRATION);
        assertThat(classifier.classify("develop", List.of("integration"))).isEqualTo(BranchKind.OTHER);
    }

    @Test
    void extractsNormalisedFeatureKey() {
        assertThat(classifier.extractFeatureKey("feature/ft-002-cashflow")).contains("FT-002");
        assertThat(classifier.extractFeatureKey("feature/FT-002")).contains("FT-002");
        assertThat(classifier.extractFeatureKey("develop")).isEmpty();
    }

    @Test
    void guessesNameFromSlug() {
        assertThat(BranchClassifier.nameFromBranch("feature/FT-002-cashflow-rounding", "FT-002")).isEqualTo("cashflow rounding");
        assertThat(BranchClassifier.nameFromBranch("feature/FT-002", "FT-002")).isEqualTo("FT-002");
    }

    @Test
    void customPattern() {
        BranchClassifier jira = new BranchClassifier("^([A-Z]+-\\d+)-.*$", List.of("trunk"));
        assertThat(jira.classify("SWAP-42-pricing", List.of())).isEqualTo(BranchKind.FEATURE);
        assertThat(jira.classify("trunk", List.of())).isEqualTo(BranchKind.MAIN);
    }
}
