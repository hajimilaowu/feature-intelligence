package io.featureintel.knowledge;

import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.project.ProjectService;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Lookup in a project that is not the demo: examples and hints come from its own code. */
class LookupServiceTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired LookupService lookup;

    @TempDir Path tmp;
    String projectKey;

    @BeforeEach
    void setUp() throws Exception {
        projectKey = "l-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(projectKey, "Payments", null);
        TestRepo repo = TestRepo.init(tmp.resolve("payments"));
        repo.commit("alice", "settlement/pom.xml", "<project/>", "init settlement")
                .commit("alice", "settlement/src/main/java/SettlementService.java", "class SettlementService {}", "settlement service")
                .commit("alice", "settlement/src/test/java/SettlementServiceTest.java", "class SettlementServiceTest {}", "settlement test")
                .commit("bob", "fx-quote/pom.xml", "<project/>", "init fx-quote")
                .commit("bob", "fx-quote/src/main/java/FxQuoteService.java", "class FxQuoteService {}", "fx quote")
                .checkout("develop", true)
                .commit("dave", "fx-quote/src/main/java/FxQuoteService.java", "rounding", "fx rounding")
                .checkout("feature/PAY-101-multi-currency-settlement", true)
                .commit("alice", "settlement/src/main/java/SettlementService.java", "multi", "PAY-101 multi currency")
                .checkout("develop", false);
        CodeRepository registered = repositories.register(projectKey, "payments", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());
    }

    @Test
    void anExactModuleNameWinsOverAFeatureWhoseNameMerelyContainsIt() {
        LookupResult r = lookup.lookup(projectKey, "最近谁改了 settlement");
        assertThat(r.targets().getFirst().kind()).isEqualTo(LookupResult.TargetKind.MODULE);
        assertThat(r.targets().getFirst().label()).endsWith("settlement");
        assertThat(r.answer()).doesNotContain("FxQuoteService").doesNotContain("fx rounding");
    }

    @Test
    void examplesAndHintsUseThisProjectsOwnNames() {
        List<String> examples = lookup.examples(projectKey);
        assertThat(examples).hasSize(4);
        assertThat(examples.get(0)).isEqualTo("multi currency settlement");
        assertThat(examples.get(1)).matches("谁负责 (SettlementService|FxQuoteService)");
        assertThat(examples.get(2)).matches("最近谁改了 (settlement|fx-quote)");
        assertThat(examples.get(3)).isEqualTo("谁依赖 PAY-101");
        assertThat(String.join(" ", examples)).doesNotContain("Test").doesNotContain("(root)");

        LookupResult none = lookup.lookup(projectKey, "谁负责 NoSuchThing");
        assertThat(none.hints().getFirst()).contains("NoSuchThing").contains(examples.get(1))
                .doesNotContain("TradeLedgerService").doesNotContain("FT-00");
    }

    @Test
    void whoBuiltAFeatureIsAnOwnerQuestion() {
        LookupResult r = lookup.lookup(projectKey, "PAY-101 是谁做的");
        assertThat(r.intent()).isEqualTo(LookupResult.Intent.OWNER);
        assertThat(r.targets().getFirst().featureKey()).isEqualTo("PAY-101");
    }
}
