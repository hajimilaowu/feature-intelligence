package io.featureintel.knowledge;

import io.featureintel.knowledge.LookupResult.Intent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LookupQueryTest {

    @Test
    void readsTheIntentAndKeepsOnlyTheNames() {
        assertThat(LookupQuery.parse("谁负责 TradeLedgerService？")).isEqualTo(new LookupQuery(Intent.OWNER, java.util.List.of("TradeLedgerService")));
        assertThat(LookupQuery.parse("最近谁改了 limit 模块")).isEqualTo(new LookupQuery(Intent.RECENT, java.util.List.of("limit")));
        assertThat(LookupQuery.parse("谁依赖 FT-006")).isEqualTo(new LookupQuery(Intent.DEPENDENTS, java.util.List.of("FT-006")));
        assertThat(LookupQuery.parse("额度谁负责")).isEqualTo(new LookupQuery(Intent.OWNER, java.util.List.of("额度")));
        assertThat(LookupQuery.parse("who owns trade-ledger/pom.xml?")).isEqualTo(new LookupQuery(Intent.OWNER, java.util.List.of("trade-ledger/pom.xml")));
    }

    @Test
    void askingWhoBuiltSomethingIsAnOwnerQuestion() {
        assertThat(LookupQuery.parse("PAY-103 是谁做的")).isEqualTo(new LookupQuery(Intent.OWNER, java.util.List.of("PAY-103")));
        assertThat(LookupQuery.parse("FxQuoteService 谁写的？")).isEqualTo(new LookupQuery(Intent.OWNER, java.util.List.of("FxQuoteService")));
        assertThat(LookupQuery.parse("谁在做 fees")).isEqualTo(new LookupQuery(Intent.OWNER, java.util.List.of("fees")));
    }

    @Test
    void withoutAQuestionWordItIsAnOverview() {
        assertThat(LookupQuery.parse("RuleEngine.java.")).isEqualTo(new LookupQuery(Intent.OVERVIEW, java.util.List.of("RuleEngine.java")));
        assertThat(LookupQuery.parse("download").intent()).isEqualTo(Intent.OVERVIEW);
        assertThat(LookupQuery.parse("谁").terms()).isEmpty();
    }
}
