package io.featureintel.git;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CodeownersParserTest {

    private final List<CodeownersRule> rules = CodeownersParser.parse(".github/CODEOWNERS", """
            # default owner
            *                 @lead
            /swap-trade/      @zhang.wei @li.na   # inline comment
            *.sql             dba@demo.local
            docs/**/*.md      @writer
            /platform/limit   @huang.li
            /legacy/
            """);

    private String owner(String path) {
        return CodeownersParser.ownerRule(rules, path).map(r -> String.join(",", r.owners())).orElse("<none>");
    }

    @Test
    void lastMatchingRuleWins() {
        assertThat(owner("README.md")).isEqualTo("@lead");
        assertThat(owner("swap-trade/src/Main.java")).isEqualTo("@zhang.wei,@li.na");
        assertThat(owner("swap-trade/db/V1.sql")).isEqualTo("dba@demo.local");
    }

    @Test
    void anchoredDirectoryDoesNotMatchNestedSameName() {
        assertThat(owner("other/swap-trade/File.java")).isEqualTo("@lead");
    }

    @Test
    void doubleStarCrossesDirectories() {
        assertThat(owner("docs/a/b/guide.md")).isEqualTo("@writer");
        assertThat(owner("docs/guide.md")).isEqualTo("@writer");
    }

    @Test
    void patternWithoutTrailingSlashCoversDirectoryContents() {
        assertThat(owner("platform/limit/src/LimitService.java")).isEqualTo("@huang.li");
    }

    @Test
    void ruleWithoutOwnersClearsOwnership() {
        assertThat(owner("legacy/Old.java")).isEqualTo("<none>");
    }

    @Test
    void keepsLineNumbers() {
        assertThat(rules.get(1).lineNo()).isEqualTo(3);
        assertThat(rules.get(1).pattern()).isEqualTo("/swap-trade/");
    }
}
