package io.featureintel.git;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModuleDetectorTest {

    @Test
    void usesMavenModulesFromRootPom() {
        var modules = ModuleDetector.detect(List.of("pom.xml", "a/pom.xml"),
                "<project><modules><module>a</module><module>services/b/</module></modules></project>");
        assertThat(modules).extracting(ModuleDetector.DetectedModule::path).containsExactly("a", "services/b", ".");
    }

    @Test
    void fallsBackToBuildFilesThenTopLevelDirectories() {
        assertThat(ModuleDetector.detect(List.of("web/package.json", "web/src/x.ts", "api/go.mod"), null))
                .extracting(ModuleDetector.DetectedModule::path).containsExactly("api", "web", ".");
        assertThat(ModuleDetector.detect(List.of("billing/x.py", "docs/a.md", ".github/x", "README.md"), null))
                .extracting(ModuleDetector.DetectedModule::path).containsExactly("billing", ".");
    }

    @Test
    void mapsFilesToLongestModulePrefix() {
        var paths = List.of(".", "services", "services/b");
        assertThat(ModuleDetector.moduleFor("services/b/src/X.java", paths)).isEqualTo("services/b");
        assertThat(ModuleDetector.moduleFor("services/c/X.java", paths)).isEqualTo("services");
        assertThat(ModuleDetector.moduleFor("servicesX/Y.java", paths)).isEqualTo(".");
        assertThat(ModuleDetector.moduleFor("pom.xml", paths)).isEqualTo(".");
    }
}
