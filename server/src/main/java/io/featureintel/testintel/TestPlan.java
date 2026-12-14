package io.featureintel.testintel;

import java.util.List;

/**
 * Tests worth running for one integration change, strongest reason first. A suggestion, not a guarantee: it is built
 * from file names, module boundaries, git history and the feature dependency graph, never from coverage data.
 */
public record TestPlan(long eventId, String repository, String sha, String title, List<SuggestedTest> tests,
                       List<Command> commands, List<String> notes) {

    public enum ReasonKind {
        /** The change itself edits this test. */
        CHANGED_IN_THIS_CHANGE,
        /** Named after a class the change edits (FooTest for Foo). */
        TESTS_CHANGED_CLASS,
        /** Changed together with the edited files in earlier commits. */
        CO_CHANGED,
        /** In a module the change edits. */
        SAME_MODULE,
        /** In a module of a feature that depends on the changed feature. */
        DEPENDENT_FEATURE
    }

    public record Reason(ReasonKind kind, String detail) {
    }

    /**
     * @param score 0–100, the strongest reason's weight (plus a little for co-change frequency)
     */
    public record SuggestedTest(String repository, String path, String module, String name, int score,
                                List<Reason> reasons) {
    }

    /** A command that runs the suggested tests of one module, for build tools we recognise. */
    public record Command(String repository, String module, String command) {
    }
}
