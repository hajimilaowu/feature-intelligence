package io.featureintel.testintel;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestFilesTest {

    @Test
    void recognisesTestsOfCommonBuildTools() {
        assertThat(List.of("a/src/test/java/FooTest.java", "FooTests.kt", "FooIT.java", "foo.test.ts", "foo.spec.tsx",
                "test_foo.py", "foo_test.py", "foo_test.go")).allMatch(TestFiles::isTest);
        assertThat(List.of("Foo.java", "Testing.java", "foo.ts", "contest.py", "latest.go")).noneMatch(TestFiles::isTest);
    }

    @Test
    void pairsATestWithTheClassItIsNamedAfter() {
        assertThat(TestFiles.testsByName("x/FooTest.java", "y/Foo.java")).isTrue();
        assertThat(TestFiles.testsByName("FooIT.java", "Foo.java")).isTrue();
        assertThat(TestFiles.testsByName("foo.spec.ts", "foo.ts")).isTrue();
        assertThat(TestFiles.testsByName("test_foo.py", "foo.py")).isTrue();
        assertThat(TestFiles.testsByName("FooBarTest.java", "Foo.java")).isFalse();
        assertThat(TestFiles.testsByName("FooTest.java", "FooTest.java")).isFalse();
    }

    @Test
    void buildsOneMavenCommandPerModule() {
        var tests = List.of(
                new TestPlan.SuggestedTest("platform", "limit/src/test/java/LimitServiceTest.java", "platform:limit", "LimitServiceTest", 100, List.of()),
                new TestPlan.SuggestedTest("platform", "limit/src/test/java/LimitFlowIT.java", "platform:limit", "LimitFlowIT", 50, List.of()),
                new TestPlan.SuggestedTest("web", "app/src/a.test.ts", "web:app", "a", 90, List.of()));
        assertThat(TestImpactService.commands(tests, Set.of("platform:limit")))
                .containsExactly(new TestPlan.Command("platform", "platform:limit",
                        "mvn -pl limit test -Dtest=LimitFlowIT,LimitServiceTest -Dsurefire.failIfNoSpecifiedTests=false"));
    }
}
