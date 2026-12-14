package io.featureintel.git;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Parses CODEOWNERS files and finds the owners of a path (the last matching rule wins). */
public final class CodeownersParser {

    /** Locations GitHub and GitLab look at, in priority order. */
    public static final List<String> LOCATIONS = List.of(".github/CODEOWNERS", "CODEOWNERS", "docs/CODEOWNERS");

    private CodeownersParser() {
    }

    public static List<CodeownersRule> parse(String file, String content) {
        List<CodeownersRule> rules = new ArrayList<>();
        String[] lines = content.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("[")) {
                continue;
            }
            int hash = line.indexOf(" #");
            if (hash > 0) {
                line = line.substring(0, hash).strip();
            }
            String[] parts = line.split("\\s+");
            String pattern = parts[0];
            List<String> owners = Arrays.stream(parts).skip(1).toList();
            rules.add(new CodeownersRule(file, i + 1, pattern, owners, CodeownersRule.compile(pattern)));
        }
        return rules;
    }

    /** Last matching rule wins; a matching rule with no owners clears ownership. */
    public static Optional<CodeownersRule> ownerRule(List<CodeownersRule> rules, String path) {
        CodeownersRule match = null;
        for (CodeownersRule rule : rules) {
            if (rule.matches(path)) {
                match = rule;
            }
        }
        return Optional.ofNullable(match).filter(r -> !r.owners().isEmpty());
    }
}
