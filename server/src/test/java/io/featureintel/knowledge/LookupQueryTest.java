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

    @Test
    void aProblemReportIsAnOwnerQuestionAboutTheBusinessName() {
        LookupQuery q = LookupQuery.parse("岗位管理页面报错了");
        assertThat(q.intent()).isEqualTo(Intent.OWNER);
        assertThat(q.terms()).containsExactly("岗位管理");
        assertThat(LookupQuery.parse("导出工资条的时候出错").terms()).containsExactly("导出工资条");
        assertThat(LookupQuery.parse("debugger").terms()).containsExactly("debugger");
        assertThat(LookupQuery.parse("我在点结算按钮的时候报错了").terms()).containsExactly("结算");
        assertThat(LookupQuery.parse("点数页面报错").terms()).containsExactly("点数");
        assertThat(LookupQuery.parse("点结算").terms()).containsExactly("点结算");
    }

    @Test
    void aStackTraceLooksForTheProjectClassesItPassedThrough() {
        LookupQuery q = LookupQuery.parse("""
                java.lang.IllegalStateException: no rate
                \tat java.base/java.util.Optional.orElseThrow(Optional.java:403)
                \tat com.acme.fx.FxQuoteService.quote(FxQuoteService.java:42)
                \tat com.acme.fx.FxController.get(FxController.java:17)
                \tat org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:885)
                """);
        assertThat(q.intent()).isEqualTo(Intent.OWNER);
        assertThat(q.terms()).containsExactly("FxQuoteService", "FxController");
        assertThat(q.frames().getFirst()).isEqualTo(new LookupQuery.Frame("com.acme.fx.FxQuoteService", "quote", "FxQuoteService.java", 42));
    }

    @Test
    void anApiPathIsLookedUpAsAnEndpoint() {
        LookupQuery q = LookupQuery.parse("POST https://erp.example.com/api/positions/42/export?x=1 返回 500");
        assertThat(q.apiMethod()).isEqualTo("POST");
        assertThat(q.apiPath()).isEqualTo("/api/positions/42/export");
        assertThat(LookupQuery.parse("谁负责 /api/positions").apiPath()).isEqualTo("/api/positions");
        assertThat(LookupQuery.parse("谁负责 fx-quote/pom.xml").apiPath()).isNull();
        assertThat(LookupQuery.parse("谁负责 /src/Main.java").apiPath()).isNull();
        assertThat(LookupQuery.parse("GET /positions").apiPath()).isEqualTo("/positions");
    }
}
