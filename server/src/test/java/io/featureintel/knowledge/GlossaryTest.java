package io.featureintel.knowledge;

import io.featureintel.git.CodeRepository;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.NotFoundException;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Business words people actually say lead to the module or feature behind them. */
class GlossaryTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired LookupService lookup;
    @Autowired GlossaryService glossary;

    @TempDir Path tmp;
    String projectKey;

    @BeforeEach
    void setUp() throws Exception {
        projectKey = "g-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(projectKey, "Payments", null);
        TestRepo repo = TestRepo.init(tmp.resolve("payments"));
        repo.commit("alice", "settlement/pom.xml", "<project/>", "init settlement")
                .commit("alice", "settlement/src/main/java/SettlementService.java", "class SettlementService {}", "settlement service")
                .commit("bob", "fx-quote/pom.xml", "<project/>", "init fx-quote")
                .commit("bob", "fx-quote/src/main/java/FxQuoteService.java", "class FxQuoteService {}", "fx quote")
                .checkout("develop", true)
                .checkout("feature/PAY-101-multi-currency-settlement", true)
                .commit("alice", "settlement/src/main/java/SettlementService.java", "multi", "PAY-101 multi currency")
                .checkout("develop", false);
        CodeRepository registered = repositories.register(projectKey, "payments", repo.dir().toString(), List.of("develop"));
        scans.scan(registered.id());
    }

    @Test
    void aBusinessWordNobodyWroteInCodeIsFoundOnceTheTeamTeachesIt() {
        LookupResult before = lookup.lookup(projectKey, "汇率报价谁负责");
        assertThat(before.targets()).isEmpty();
        assertThat(String.join(" ", before.hints())).contains("业务词表");

        GlossaryService.Term term = glossary.add(projectKey, "汇率报价", "fx-quote", null);
        assertThat(term.kind()).isEqualTo("MODULE");
        assertThat(term.target()).isEqualTo("payments:fx-quote");

        LookupResult after = lookup.lookup(projectKey, "汇率报价谁负责");
        assertThat(after.targets().getFirst().kind()).isEqualTo(LookupResult.TargetKind.MODULE);
        assertThat(after.targets().getFirst().label()).isEqualTo("payments:fx-quote");
        assertThat(after.contacts()).isNotEmpty();
        assertThat(after.contacts().getFirst().name()).isEqualTo("bob");
        assertThat(after.hints()).anyMatch(h -> h.contains("「汇率报价」对应 payments:fx-quote"));
    }

    @Test
    void aWordCanPointAtAFeature() {
        glossary.add(projectKey, "多币种结算", "pay-101", null);
        LookupResult r = lookup.lookup(projectKey, "多币种结算是谁做的");
        assertThat(r.targets().getFirst().featureKey()).isEqualTo("PAY-101");
    }

    @Test
    void badTargetsAndDuplicatesAreRejectedAndTermsCanBeRemoved() {
        assertThatThrownBy(() -> glossary.add(projectKey, "清算", "nowhere", null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> glossary.add(projectKey, "x", "fx-quote", null)).isInstanceOf(BadRequestException.class);
        GlossaryService.Term t = glossary.add(projectKey, "报价", "payments:fx-quote", null);
        assertThatThrownBy(() -> glossary.add(projectKey, "报价", "fx-quote", null)).isInstanceOf(BadRequestException.class);
        assertThat(glossary.list(projectKey)).hasSize(1);
        glossary.remove(projectKey, t.id());
        assertThat(glossary.list(projectKey)).isEmpty();
    }
}
