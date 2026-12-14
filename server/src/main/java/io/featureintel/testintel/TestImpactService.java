package io.featureintel.testintel;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.GitReader;
import io.featureintel.git.ModuleDetector;
import io.featureintel.impact.IntegrationChanges;
import io.featureintel.shared.Confirmation;
import io.featureintel.shared.NotFoundException;
import io.featureintel.testintel.TestPlan.*;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Suggests which tests to run for a change that landed on an integration branch. Five signals, strongest first:
 * the change edits the test; the test is named after an edited class; the test changed together with the edited
 * files before; the test lives in an edited module; the test belongs to a feature that depends on the changed one.
 * All of it is read from the repository and the feature graph, so it works without coverage tooling or CI access.
 */
@Service
public class TestImpactService {

    static final int MAX_TESTS = 60;
    static final int MAX_HISTORY_FILES = 10;
    static final int HISTORY_DEPTH = 40;
    static final int BULK_COMMIT_FILES = 40;
    /** One shared commit can be chance; two or more is a habit worth a suggestion. */
    static final int MIN_CO_CHANGES = 2;

    private static final Map<ReasonKind, Integer> WEIGHT = Map.of(
            ReasonKind.CHANGED_IN_THIS_CHANGE, 100,
            ReasonKind.TESTS_CHANGED_CLASS, 90,
            ReasonKind.CO_CHANGED, 55,
            ReasonKind.SAME_MODULE, 50,
            ReasonKind.DEPENDENT_FEATURE, 30);

    private final IntegrationChanges changes;
    private final GitQueries git;
    private final GitReader reader;
    private final FeatureService features;

    TestImpactService(IntegrationChanges changes, GitQueries git, GitReader reader, FeatureService features) {
        this.changes = changes;
        this.git = git;
        this.reader = reader;
        this.features = features;
    }

    /** A test file found in a repository, with the module it belongs to. */
    private record TestFile(CodeRepository repository, String path, CodeModule module) {
        String key() {
            return repository.name() + ":" + path;
        }
    }

    private static final class Candidate {
        final TestFile file;
        final List<Reason> reasons = new ArrayList<>();
        int coChanges;

        Candidate(TestFile file) {
            this.file = file;
        }

        void add(ReasonKind kind, String detail) {
            if (reasons.stream().noneMatch(r -> r.kind() == kind)) {
                reasons.add(new Reason(kind, detail));
            }
        }

        int score() {
            int best = reasons.stream().mapToInt(r -> WEIGHT.get(r.kind())).max().orElse(0);
            if (coChanges > 0) {
                best = Math.max(best, Math.min(WEIGHT.get(ReasonKind.CO_CHANGED) + 5 * (coChanges - MIN_CO_CHANGES), 85));
            }
            return Math.min(100, best + (reasons.size() > 1 ? 3 : 0));
        }
    }

    public TestPlan plan(long eventId) {
        IntegrationChanges.Facts change = changes.forEvent(eventId)
                .orElseThrow(() -> new NotFoundException("Change not found: " + eventId));
        CodeRepository repository = git.repository(change.repositoryId());
        List<CodeModule> repoModules = git.modulesOfRepository(repository.id());
        List<String> notes = new ArrayList<>();
        Map<String, Candidate> candidates = new LinkedHashMap<>();

        List<TestFile> repoTests = tests(repository, repoModules);
        List<IntegrationChanges.ChangedPath> changedSources = change.files().stream()
                .filter(f -> !TestFiles.isTest(f.path())).toList();
        Set<String> changedModules = change.files().stream().map(IntegrationChanges.ChangedPath::modulePath)
                .filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new));

        // 1. Tests the change edits.
        for (IntegrationChanges.ChangedPath f : change.files()) {
            if (TestFiles.isTest(f.path())) {
                repoTests.stream().filter(t -> t.path().equals(f.path())).findFirst().ifPresent(t ->
                        candidate(candidates, t).add(ReasonKind.CHANGED_IN_THIS_CHANGE, "这次变更改了这个测试"));
            }
        }

        // 2. Tests named after an edited class.
        Set<String> untested = new TreeSet<>();
        for (IntegrationChanges.ChangedPath f : changedSources) {
            boolean found = false;
            for (TestFile t : repoTests) {
                if (TestFiles.testsByName(t.path(), f.path())) {
                    candidate(candidates, t).add(ReasonKind.TESTS_CHANGED_CLASS, "测的是改动的 " + TestFiles.fileName(f.path()));
                    found = true;
                }
            }
            if (!found && isCode(f.path())) {
                untested.add(TestFiles.fileName(f.path()));
            }
        }

        // 3. Tests that changed together with the edited files before.
        Map<String, TestFile> testsByPath = repoTests.stream().collect(Collectors.toMap(TestFile::path, t -> t, (a, b) -> a));
        Map<String, Set<String>> coChangedWith = new HashMap<>();
        Map<String, Set<String>> coChangeCommits = new HashMap<>();
        for (IntegrationChanges.ChangedPath f : changedSources.stream().limit(MAX_HISTORY_FILES).toList()) {
            for (GitReader.PathCommit c : reader.history(repository, f.path(), HISTORY_DEPTH, true)) {
                // The change itself is counted above; bulk commits (imports, formatting, the first commit) say nothing.
                if (c.sha().equals(change.sha()) || c.root() || c.files().size() > BULK_COMMIT_FILES) {
                    continue;
                }
                for (String other : c.files()) {
                    if (testsByPath.containsKey(other)) {
                        coChangeCommits.computeIfAbsent(other, k -> new HashSet<>()).add(c.sha());
                        coChangedWith.computeIfAbsent(other, k -> new TreeSet<>()).add(TestFiles.fileName(f.path()));
                    }
                }
            }
        }
        coChangeCommits.forEach((path, commits) -> {
            if (commits.size() < MIN_CO_CHANGES) {
                return;
            }
            Candidate c = candidate(candidates, testsByPath.get(path));
            c.coChanges = commits.size();
            c.add(ReasonKind.CO_CHANGED, "过去 " + commits.size() + " 次和 " + String.join("、", coChangedWith.get(path)) + " 一起修改");
        });

        // 4. Tests in the edited modules.
        for (TestFile t : repoTests) {
            if (t.module() != null && changedModules.contains(t.module().path())) {
                candidate(candidates, t).add(ReasonKind.SAME_MODULE, "在改动的模块 " + t.module().qualifiedName() + " 里");
            }
        }

        // 5. Tests of features that depend on the changed feature (possibly in other repositories).
        if (change.featureKey() != null) {
            features.find(change.projectId(), change.featureKey()).ifPresent(changed ->
                    dependentFeatureTests(change, changed, candidates, notes));
        }

        List<SuggestedTest> tests = candidates.values().stream()
                .sorted(Comparator.comparing(Candidate::score).reversed().thenComparing(c -> c.file.key()))
                .limit(MAX_TESTS)
                .map(c -> new SuggestedTest(c.file.repository().name(), c.file.path(),
                        c.file.module() == null ? null : c.file.module().qualifiedName(), TestFiles.baseName(c.file.path()),
                        c.score(), List.copyOf(c.reasons)))
                .toList();

        if (change.files().isEmpty()) {
            notes.add("这次合入相对上一个版本没有文件改动（比如空合并），不需要额外跑测试");
        } else if (tests.isEmpty()) {
            notes.add("改动的模块里没有找到测试文件，建议为 " + String.join("、", changedModules.isEmpty() ? Set.of(change.repository()) : changedModules) + " 补充测试");
        }
        if (!untested.isEmpty()) {
            notes.add("没有找到同名测试的改动文件：" + String.join("、", untested));
        }
        if (candidates.size() > MAX_TESTS) {
            notes.add("共有 " + candidates.size() + " 个相关测试，这里列出得分最高的 " + MAX_TESTS + " 个");
        }
        Set<String> mavenModules = candidates.values().stream().map(c -> c.file.module())
                .filter(m -> m != null && m.kind().equals("MAVEN_MODULE")).map(CodeModule::qualifiedName)
                .collect(Collectors.toSet());
        return new TestPlan(eventId, change.repository(), change.sha(), change.title(), tests,
                commands(tests, mavenModules), notes);
    }

    private void dependentFeatureTests(IntegrationChanges.Facts change, Feature changed, Map<String, Candidate> candidates,
                                       List<String> notes) {
        FeatureDetail detail = features.detail(changed);
        Map<Long, List<TestFile>> testsByRepo = new HashMap<>();
        for (FeatureDetail.DependencyLink link : detail.dependedBy()) {
            if (link.confirmation() == Confirmation.REJECTED) {
                continue;
            }
            Optional<Feature> dependent = features.find(change.projectId(), link.featureKey());
            if (dependent.isEmpty()) {
                continue;
            }
            String why = link.featureKey() + " " + link.featureName() + " 依赖 " + changed.key() + " " + changed.name();
            for (FeatureDetail.ModuleLink m : features.detail(dependent.get()).modules()) {
                if (m.confirmation() == Confirmation.REJECTED) {
                    continue;
                }
                CodeModule module = git.module(m.moduleId());
                List<TestFile> repoTests = testsByRepo.computeIfAbsent(module.repositoryId(), id -> {
                    CodeRepository repo = git.repository(id);
                    return tests(repo, git.modulesOfRepository(id));
                });
                for (TestFile t : repoTests) {
                    if (t.module() != null && t.module().id() == module.id()) {
                        candidate(candidates, t).add(ReasonKind.DEPENDENT_FEATURE, why);
                    }
                }
            }
        }
        if (testsByRepo.keySet().stream().anyMatch(id -> id != change.repositoryId())) {
            notes.add("依赖它的 Feature 在其他仓库里也有测试，合入后建议一起跑");
        }
    }

    private List<TestFile> tests(CodeRepository repository, List<CodeModule> modules) {
        Map<String, CodeModule> byPath = modules.stream().collect(Collectors.toMap(CodeModule::path, m -> m, (a, b) -> a));
        List<TestFile> result = new ArrayList<>();
        for (String path : reader.files(repository)) {
            if (TestFiles.isTest(path)) {
                String modulePath = ModuleDetector.moduleFor(path, byPath.keySet());
                result.add(new TestFile(repository, path, modulePath == null ? null : byPath.get(modulePath)));
            }
        }
        return result;
    }

    private static Candidate candidate(Map<String, Candidate> candidates, TestFile file) {
        return candidates.computeIfAbsent(file.key(), k -> new Candidate(file));
    }

    private static boolean isCode(String path) {
        return path.matches(".*\\.(java|kt|groovy|scala|ts|tsx|js|jsx|py|go)$");
    }

    /** One Maven command per Maven module; other build tools get no command (the list still applies). */
    static List<Command> commands(List<SuggestedTest> tests, Set<String> mavenModules) {
        Map<String, List<SuggestedTest>> byModule = tests.stream()
                .filter(t -> t.module() != null && mavenModules.contains(t.module()) && TestFiles.isJava(t.path()))
                .collect(Collectors.groupingBy(SuggestedTest::module, TreeMap::new, Collectors.toList()));
        List<Command> result = new ArrayList<>();
        byModule.forEach((module, list) -> {
            String repository = list.getFirst().repository();
            String path = module.substring(module.indexOf(':') + 1);
            String classes = list.stream().map(SuggestedTest::name).distinct().sorted().collect(Collectors.joining(","));
            String selector = "-pl " + path + " ";
            result.add(new Command(repository, module,
                    "mvn " + selector + "test -Dtest=" + classes + " -Dsurefire.failIfNoSpecifiedTests=false"));
        });
        return result;
    }
}
