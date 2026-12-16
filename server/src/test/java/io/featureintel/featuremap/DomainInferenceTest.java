package io.featureintel.featuremap;

import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.project.ProjectService;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Features nobody classified are shown with the domain they share code with, marked as a guess; the README root is not a module. */
class DomainInferenceTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired FeatureService features;
    @Autowired FeatureMapService map;
    @Autowired GitQueries git;

    @TempDir Path tmp;

    @Test
    void anUnclassifiedFeatureJoinsTheDomainItSharesModulesWith() throws Exception {
        String key = "d-" + UUID.randomUUID().toString().substring(0, 8);
        long projectId = projects.create(key, "Payments", null).id();
        TestRepo repo = TestRepo.init(tmp.resolve("payments"));
        repo.commit("alice", "README.md", "# payments", "readme")
                .commit("alice", "settlement/pom.xml", "<project/>", "init settlement")
                .commit("bob", "fx-quote/pom.xml", "<project/>", "init fx-quote")
                .checkout("develop", true)
                .checkout("feature/PAY-101-multi-currency-settlement", true)
                .commit("alice", "settlement/src/S.java", "multi", "PAY-101 multi currency")
                .checkout("develop", false);
        CodeRepository registered = repositories.register(key, "payments", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());

        long settlementDomain = projects.ensureDomain(projectId, "结算", 1).id();
        features.update(key, "PAY-101", new FeatureService.UpdateFeature(null, null, settlementDomain, null, null, null), null);
        features.create(key, new FeatureService.CreateFeature("PAY-102", "settlement report", null, null, null, FeatureStatus.ACTIVE));
        features.create(key, new FeatureService.CreateFeature("PAY-103", "fx alerts", null, null, null, FeatureStatus.ACTIVE));
        CodeModule settlement = git.modules(projectId).stream().filter(m -> m.path().equals("settlement")).findFirst().orElseThrow();
        features.linkModule(key, "PAY-102", settlement.id());

        FeatureMapView view = map.build(key);
        FeatureMapView.Domain domain = view.domains().stream().filter(d -> d.name().equals("结算")).findFirst().orElseThrow();
        assertThat(domain.features()).extracting(FeatureMapView.FeatureCard::key).containsExactlyInAnyOrder("PAY-101", "PAY-102");
        FeatureMapView.FeatureCard guessed = domain.features().stream().filter(c -> c.key().equals("PAY-102")).findFirst().orElseThrow();
        assertThat(guessed.domainHint()).contains("PAY-101 共用 payments:settlement");
        assertThat(domain.features().stream().filter(c -> c.key().equals("PAY-101")).findFirst().orElseThrow().domainHint()).isNull();

        FeatureMapView.Domain unclassified = view.domains().stream().filter(d -> d.name().equals("未归类")).findFirst().orElseThrow();
        assertThat(unclassified.features()).extracting(FeatureMapView.FeatureCard::key).containsExactly("PAY-103");

        assertThat(view.modules()).extracting(FeatureMapView.ModuleCard::path).doesNotContain(".");
        repo.close();
    }
}
