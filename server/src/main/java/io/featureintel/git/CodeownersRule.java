package io.featureintel.git;

import java.util.List;
import java.util.regex.Pattern;

/**
 * One CODEOWNERS line. Matching follows GitHub's gitignore-style semantics:
 * a leading "/" anchors to the repository root, a pattern without a slash matches at any depth,
 * a trailing "/" matches everything below a directory, "*" does not cross "/", "**" does.
 */
public record CodeownersRule(String file, int lineNo, String pattern, List<String> owners, Pattern regex) {

    public boolean matches(String path) {
        return regex.matcher(path).matches();
    }

    static Pattern compile(String pattern) {
        String p = pattern;
        boolean anchored = p.startsWith("/");
        if (anchored) {
            p = p.substring(1);
        }
        boolean directory = p.endsWith("/");
        if (directory) {
            p = p.substring(0, p.length() - 1);
        }
        // A pattern containing a slash in the middle is relative to the root as well.
        if (p.contains("/")) {
            anchored = true;
        }
        StringBuilder re = new StringBuilder();
        re.append(anchored ? "^" : "^(?:.*/)?");
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '*') {
                boolean dbl = i + 1 < p.length() && p.charAt(i + 1) == '*';
                if (dbl) {
                    i++;
                    boolean slashAfter = i + 1 < p.length() && p.charAt(i + 1) == '/';
                    if (slashAfter) {
                        i++;
                        re.append("(?:.*/)?");
                    } else {
                        re.append(".*");
                    }
                } else {
                    re.append("[^/]*");
                }
            } else if (c == '?') {
                re.append("[^/]");
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        if (p.equals("*") && !anchored) {
            return Pattern.compile(".*");
        }
        // Matching a directory (or a file) also covers everything below it.
        re.append(directory ? "/.*" : "(?:/.*)?");
        re.append("$");
        return Pattern.compile(re.toString());
    }
}
