package io.featureintel.testintel;

import java.util.Set;
import java.util.Locale;
import java.util.regex.Pattern;

/** Recognises test files by the conventions of common build tools; no build output is needed. */
final class TestFiles {

    private static final Pattern JVM_TEST = Pattern.compile(".*(Test|Tests|IT|ITCase|Spec)\\.(java|kt|groovy|scala)$");
    private static final Pattern JS_TEST = Pattern.compile(".*\\.(test|spec)\\.(ts|tsx|js|jsx|mjs)$");
    private static final Pattern PY_TEST = Pattern.compile("(test_.*|.*_test)\\.py$");
    private static final Pattern GO_TEST = Pattern.compile(".*_test\\.go$");

    private TestFiles() {
    }

    static boolean isTest(String path) {
        String name = fileName(path);
        return JVM_TEST.matcher(name).matches() || JS_TEST.matcher(name).matches()
                || PY_TEST.matcher(name).matches() || GO_TEST.matcher(name).matches();
    }

    static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** File name without its extension(s): TradeLedgerService.java → TradeLedgerService, a.test.ts → a. */
    static String baseName(String path) {
        String name = fileName(path);
        int dot = name.indexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /** Whether {@code test} is, by name, the test for {@code source} (FooTest, FooTests, FooIT, TestFoo, test_foo, foo.test). */
    static boolean testsByName(String test, String source) {
        if (isTest(source) || !isTest(test)) {
            return false;
        }
        String ls = baseName(source).toLowerCase(Locale.ROOT);
        String lt = baseName(test).toLowerCase(Locale.ROOT);
        if (ls.isEmpty()) {
            return false;
        }
        if (Set.of(ls + "test", ls + "tests", ls + "it", ls + "spec", "test" + ls, "test_" + ls, ls + "_test").contains(lt)) {
            return true;
        }
        // foo.ts → foo.test.ts / foo.spec.ts: same base name, test suffix in the extension.
        return lt.equals(ls);
    }

    static boolean isJava(String path) {
        return path.endsWith(".java");
    }
}
