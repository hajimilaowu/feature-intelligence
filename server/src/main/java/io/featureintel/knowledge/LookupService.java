package io.featureintel.knowledge;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.git.CodeModule;
import io.featureintel.git.Branch;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.EndpointExtractor;
import io.featureintel.git.GitQueries;
import io.featureintel.git.GitReader;
import io.featureintel.git.ModuleDetector;
import io.featureintel.knowledge.LookupResult.*;
import io.featureintel.ownership.ModuleOwnership;
import io.featureintel.ownership.OwnershipRole;
import io.featureintel.ownership.OwnershipService;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.Confirmation;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Answers "who owns / who changed / what depends on X" for a feature, module, file or class name, from data the
 * project already has: feature owners, the ownership scores (with their evidence), CODEOWNERS, git history at the
 * reference branch and the feature dependency graph. No language model and no external service is involved, so an
 * answer is only as good as the evidence it lists, and it always lists it.
 */
@Service
public class LookupService {

    static final int MAX_TARGETS = 8;
    static final int MAX_FILES = 12;
    static final int RECENT_PER_TARGET = 6;
    private static final List<OwnershipRole> OWNER_ROLES = List.of(OwnershipRole.MAINTAINER, OwnershipRole.CODEOWNER,
            OwnershipRole.CONTRIBUTOR, OwnershipRole.RECENT_MODIFIER);

    private final ProjectService projects;
    private final FeatureService features;
    private final GitQueries git;
    private final GitReader reader;
    private final OwnershipService ownership;
    private final PersonService people;
    private final GlossaryService glossary;

    LookupService(ProjectService projects, FeatureService features, GitQueries git, GitReader reader,
                  OwnershipService ownership, PersonService people, GlossaryService glossary) {
        this.glossary = glossary;
        this.projects = projects;
        this.features = features;
        this.git = git;
        this.reader = reader;
        this.ownership = ownership;
        this.people = people;
    }

    /** A matched target with the module ids it covers, before evidence is gathered. */
    private record Match(Target target, Feature feature, CodeRepository repository, List<CodeModule> modules) {
    }

    /** Exact hits (a feature key, a module or class name) come before partial ones, whatever kind they are. */
    private record Hits(List<Match> exact, List<Match> partial) {
    }

    /**
     * Up to four questions built from this project's own features, modules and classes, so the examples on the page
     * and in hints always work here. The first is a feature's name as people say it, for those who don't read code.
     */
    public List<String> examples(String projectKey) {
        Project project = projects.getByKey(projectKey);
        List<String> result = new ArrayList<>();
        List<CodeModule> modules = git.modules(project.id()).stream().filter(m -> !m.path().equals(".")).toList();
        Set<String> modulePaths = modules.stream().map(CodeModule::path).collect(Collectors.toSet());
        exampleClass(git.repositories(project.id()), modulePaths).ifPresent(c -> result.add("谁负责 " + c));
        modules.stream().map(CodeModule::name).findFirst().ifPresent(m -> result.add("最近谁改了 " + m));
        List<Feature> all = features.list(project.id());
        all.stream().filter(f -> f.status() != io.featureintel.feature.FeatureStatus.ARCHIVED && !f.name().equals(f.key()))
                .min(Comparator.comparing((Feature f) -> f.name().codePoints().noneMatch(c -> c > 0x2e80))
                        .thenComparing(Feature::key))
                .ifPresent(f -> result.addFirst(f.name()));
        all.stream().filter(f -> !features.detail(f).dependedBy().isEmpty()).findFirst()
                .or(() -> all.stream().findFirst())
                .ifPresent(f -> result.add("谁依赖 " + f.key()));
        return result;
    }

    private static final Set<String> SOURCE_EXTENSIONS = Set.of("java", "kt", "scala", "go", "py", "ts", "tsx", "js", "cs", "rb");

    /** A main (non-test) source class inside a module, preferring the module with the most such files. */
    private Optional<String> exampleClass(List<CodeRepository> repositories, Set<String> modulePaths) {
        Map<String, List<String>> classesByModule = new TreeMap<>();
        for (CodeRepository repo : repositories) {
            for (String path : reader.files(repo)) {
                String fileName = path.substring(path.lastIndexOf('/') + 1);
                int dot = fileName.lastIndexOf('.');
                if (dot <= 0 || !SOURCE_EXTENSIONS.contains(fileName.substring(dot + 1)) || looksLikeTest(path, fileName.substring(0, dot))
                        || !Character.isUpperCase(fileName.charAt(0))) {
                    continue;
                }
                String module = ModuleDetector.moduleFor(path, modulePaths);
                if (!module.equals(".")) {
                    classesByModule.computeIfAbsent(module, k -> new ArrayList<>()).add(fileName.substring(0, dot));
                }
            }
        }
        return classesByModule.values().stream().max(Comparator.comparingInt(List::size))
                .map(list -> list.stream().sorted().findFirst().orElseThrow());
    }

    private static boolean looksLikeTest(String path, String baseName) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.contains("/test/") || lower.contains("/tests/") || lower.startsWith("test/")
                || baseName.endsWith("Test") || baseName.endsWith("Tests") || baseName.endsWith("IT")
                || baseName.endsWith("Spec") || baseName.startsWith("Test");
    }

    private String examplesHint(String projectKey, String lead) {
        List<String> examples = examples(projectKey);
        return examples.isEmpty() ? lead + "说一个 Feature 编号、模块名或类名。"
                : lead + "可以这样问：" + examples.stream().map(e -> "「" + e + "」").collect(Collectors.joining(""));
    }

    public LookupResult lookup(String projectKey, String question) {
        Project project = projects.getByKey(projectKey);
        LookupQuery query = LookupQuery.parse(question);
        if (query.terms().isEmpty()) {
            return LookupResult.empty(question, query.intent(), List.of(examplesHint(projectKey, "说一个功能、模块、类名，或者贴一段报错。")));
        }

        List<CodeRepository> repositories = git.repositories(project.id());
        List<CodeModule> modules = git.modules(project.id());
        Map<Long, Person> personById = people.byId(project.id());
        List<Feature> allFeatures = features.list(project.id());
        Map<Long, FeatureDetail> details = new HashMap<>();
        List<String> notes = new ArrayList<>();
        List<Owner> extraOwners = new ArrayList<>();

        List<Match> matches = new ArrayList<>();
        if (query.apiPath() != null) {
            matches.addAll(matchEndpoints(query, repositories, modules, notes));
        }
        List<String> terms = query.apiPath() != null ? List.of() : query.terms();
        Hits featureHits = matchFeatures(question, terms, allFeatures, modules, details);
        Hits moduleHits = matchModules(terms, modules);
        Hits fileHits = matchFiles(terms, repositories, modules);
        List<Match> exactFiles = query.frames().isEmpty() ? fileHits.exact() : inFrameOrder(fileHits.exact(), query, notes);
        matches.addAll(featureHits.exact());
        matches.addAll(matchGlossary(project.id(), question, allFeatures, modules, details, notes));
        matches.addAll(matchTickets(project.id(), terms, allFeatures, modules, repositories, personById, notes, extraOwners));
        matches.addAll(moduleHits.exact());
        matches.addAll(exactFiles);
        matches.addAll(featureHits.partial());
        if (matches.isEmpty() && query.frames().isEmpty() && query.apiPath() == null) {
            // No name matched: look for the words where people write business names — page titles, menus, messages
            // and comments in the code, and commit messages.
            matches.addAll(matchText(project.id(), terms, repositories, modules, notes, extraOwners));
        }
        matches.addAll(moduleHits.partial());
        matches.addAll(fileHits.partial());
        List<Match> unique = dedupe(matches);
        List<Match> targets = unique.stream().limit(MAX_TARGETS).toList();

        if (targets.isEmpty()) {
            List<String> hints = new ArrayList<>(notes);
            hints.add(examplesHint(projectKey, "没有找到「" + String.join(" ", query.terms()) + "」。"));
            hints.add("如果这是一个业务叫法，可以在业务词表里把它对应到模块或 Feature，以后大家都能搜到。");
            return LookupResult.empty(question, query.intent(), hints);
        }

        List<Owner> owners = new ArrayList<>(extraOwners);
        owners.addAll(owners(targets, personById));
        List<RecentChange> recent = recentChanges(targets, project.id());
        List<Dependent> dependents = dependents(targets, allFeatures, details, personById);
        Match first = targets.getFirst();
        if (first.target().kind() == TargetKind.FILE && first.repository() != null) {
            owners.addAll(fileAuthors(project.id(), first));
        }
        List<FeatureInfo> featureInfo = featureInfo(first, allFeatures, details, personById);
        List<LookupResult.Contact> contacts = contacts(first, owners, featureInfo, allFeatures, personById);
        String answer = answer(query.intent(), first, owners, recent, dependents);
        List<String> hints = new ArrayList<>(notes);
        if (unique.size() > 1) {
            hints.add("「" + String.join(" ", query.terms()) + "」匹配到 " + unique.size() + " 个对象，上面的回答针对第一个："
                    + first.target().label());
        }
        return new LookupResult(question, query.intent(), answer, targets.stream().map(Match::target).toList(),
                owners, recent, dependents, hints, contacts, featureInfo);
    }

    // --- endpoints, stack traces, tickets and business words ------------------------------------------------------

    private List<Match> matchEndpoints(LookupQuery query, List<CodeRepository> repositories, List<CodeModule> modules,
                                       List<String> notes) {
        List<Match> result = new ArrayList<>();
        for (CodeRepository repo : repositories) {
            for (EndpointExtractor.Endpoint e : reader.endpoints(repo)) {
                boolean methodFits = query.apiMethod() == null || e.method().equals("ANY") || e.method().equals(query.apiMethod());
                if (methodFits && EndpointExtractor.matches(e.path(), query.apiPath())) {
                    result.add(fileMatch(repo, e.file(), modules));
                    if (notes.size() < 3) {
                        notes.add("接口 " + (e.method().equals("ANY") ? "" : e.method() + " ") + e.path() + " 定义在 "
                                + e.file().substring(e.file().lastIndexOf('/') + 1) + " 第 " + e.line() + " 行");
                    }
                }
            }
        }
        if (result.isEmpty()) {
            notes.add("代码里没有找到声明接口 " + EndpointExtractor.normalise(query.apiPath()) + " 的地方。");
        }
        return result;
    }

    /** Files named in a stack trace, innermost project frame first, preferring the file whose package fits. */
    private List<Match> inFrameOrder(List<Match> files, LookupQuery query, List<String> notes) {
        List<Match> ordered = new ArrayList<>();
        for (LookupQuery.Frame f : query.frames()) {
            String packagePath = f.className().replace('.', '/');
            List<Match> named = files.stream().filter(m -> m.target().path().endsWith("/" + f.file())
                    || m.target().path().equals(f.file())).toList();
            List<Match> exactPackage = named.stream().filter(m -> m.target().path().contains(packagePath)).toList();
            for (Match m : exactPackage.isEmpty() ? named : exactPackage) {
                if (!ordered.contains(m)) {
                    if (ordered.isEmpty()) {
                        notes.add("报错经过的第一处项目代码：" + simpleName(f.className()) + "." + f.method() + "（"
                                + f.file() + ":" + f.line() + "）");
                    }
                    ordered.add(m);
                }
            }
        }
        if (ordered.isEmpty()) {
            notes.add("报错里的类都不在这个项目的代码里，可能出在依赖的库或别的系统。");
        }
        return ordered;
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private static final java.util.regex.Pattern TICKET = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9]*-\\d+");
    private static final int TICKET_COMMITS = 20;

    /**
     * A ticket id that is not a feature key: the branch named after it, or the commits that mention it on the reference
     * branch, and the people who made them.
     */
    private List<Match> matchTickets(long projectId, List<String> terms, List<Feature> all, List<CodeModule> modules,
                                     List<CodeRepository> repositories, Map<Long, Person> personById, List<String> notes,
                                     List<Owner> extraOwners) {
        List<Match> result = new ArrayList<>();
        Set<String> featureKeys = all.stream().map(f -> f.key().toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
        for (String term : terms) {
            if (!TICKET.matcher(term).matches() || featureKeys.contains(term.toUpperCase(Locale.ROOT))) {
                continue;
            }
            String lower = term.toLowerCase(Locale.ROOT);
            for (Branch b : git.branchesOfProject(projectId)) {
                if (b.featureKey() != null && !b.deleted() && b.name().toLowerCase(Locale.ROOT).contains(lower)) {
                    all.stream().filter(f -> f.key().equals(b.featureKey())).findFirst().ifPresent(f -> {
                        result.addAll(matchFeatures(f.key(), List.of(f.key()), List.of(f), modules, new HashMap<>()).exact());
                        notes.add("工单 " + term + " 在分支 " + b.name() + " 上，属于 " + f.key() + "。");
                    });
                }
            }
            Map<Long, Integer> moduleScore = new LinkedHashMap<>();
            Map<Long, CodeModule> moduleById = modules.stream().collect(Collectors.toMap(CodeModule::id, m -> m));
            List<GitReader.PathCommit> commits = new ArrayList<>();
            for (CodeRepository repo : repositories) {
                Map<String, CodeModule> byPath = modules.stream().filter(m -> m.repositoryId() == repo.id())
                        .collect(Collectors.toMap(CodeModule::path, m -> m, (a, b) -> a));
                for (GitReader.PathCommit c : reader.commitsMentioning(repo, term, TICKET_COMMITS)) {
                    commits.add(c);
                    for (String file : c.files()) {
                        CodeModule m = byPath.get(ModuleDetector.moduleFor(file, byPath.keySet()));
                        if (m != null && !m.path().equals(".")) {
                            moduleScore.merge(m.id(), 1, Integer::sum);
                        }
                    }
                }
            }
            if (commits.isEmpty()) {
                continue;
            }
            commits.sort(Comparator.comparing(GitReader.PathCommit::committedAt).reversed());
            GitReader.PathCommit latest = commits.getFirst();
            notes.add("工单 " + term + " 出现在 " + commits.size() + " 条提交说明里，最近一次是 " + latest.authorName()
                    + " 的「" + latest.title() + "」（" + latest.sha().substring(0, 7) + "）。");
            List<Match> moduleMatches = moduleScore.entrySet().stream()
                    .sorted(Map.Entry.<Long, Integer>comparingByValue().reversed()).limit(3)
                    .map(e -> moduleMatch(moduleById.get(e.getKey()))).toList();
            result.addAll(moduleMatches);
            if (!moduleMatches.isEmpty()) {
                String label = moduleMatches.getFirst().target().label();
                Map<String, Long> byAuthor = commits.stream().collect(Collectors.groupingBy(GitReader.PathCommit::authorEmail,
                        LinkedHashMap::new, Collectors.counting()));
                byAuthor.forEach((email, count) -> people.byEmail(projectId, email).ifPresent(p -> extraOwners.add(
                        new Owner(label, null, p.id(), p.displayName(), p.primaryEmail(), "TICKET_AUTHOR", null, null,
                                Map.of("ticket", term, "commits", count)))));
            }
        }
        return result;
    }

    private static final int TEXT_FILES_PER_TERM = 60;
    private static final int TEXT_COMMITS_PER_TERM = 30;

    /**
     * Business words ("岗位管理") are rarely class names, but they are in the code people wrote: page titles, menus,
     * messages, comments, and in commit messages. The modules where they appear most are the answer.
     */
    private List<Match> matchText(long projectId, List<String> terms, List<CodeRepository> repositories,
                                  List<CodeModule> modules, List<String> notes, List<Owner> extraOwners) {
        String phrase = String.join(" ", terms).strip();
        List<String> needles = phrase.codePointCount(0, phrase.length()) >= 2 ? List.of(phrase) : List.of();
        if (terms.size() > 1) {
            needles = terms.stream().filter(t -> t.codePointCount(0, t.length()) >= 2).toList();
        }
        Map<Long, CodeModule> moduleById = modules.stream().collect(Collectors.toMap(CodeModule::id, m -> m));
        Map<Long, int[]> evidence = new LinkedHashMap<>();
        // Who wrote the code and the commits where the words appear: per module, commits per author email.
        Map<Long, Map<String, Integer>> writers = new HashMap<>();
        for (String needle : needles) {
            for (CodeRepository repo : repositories) {
                Map<String, CodeModule> byPath = modules.stream().filter(m -> m.repositoryId() == repo.id())
                        .collect(Collectors.toMap(CodeModule::path, m -> m, (a, b) -> a));
                for (String file : reader.filesContaining(repo, needle, TEXT_FILES_PER_TERM)) {
                    CodeModule m = byPath.get(ModuleDetector.moduleFor(file, byPath.keySet()));
                    if (m != null && !m.path().equals(".")) {
                        evidence.computeIfAbsent(m.id(), k -> new int[2])[0]++;
                        if (evidence.get(m.id())[0] <= TEXT_FILES_WITH_AUTHORS) {
                            for (GitReader.PathCommit c : reader.history(repo, file, FILE_HISTORY, false)) {
                                writers.computeIfAbsent(m.id(), k -> new HashMap<>()).merge(c.authorEmail(), 1, Integer::sum);
                            }
                        }
                    }
                }
                for (GitReader.PathCommit c : reader.commitsMentioning(repo, needle, TEXT_COMMITS_PER_TERM)) {
                    c.files().stream().map(f -> byPath.get(ModuleDetector.moduleFor(f, byPath.keySet())))
                            .filter(m -> m != null && !m.path().equals(".")).distinct()
                            .forEach(m -> {
                                evidence.computeIfAbsent(m.id(), k -> new int[2])[1]++;
                                writers.computeIfAbsent(m.id(), k -> new HashMap<>()).merge(c.authorEmail(), 1, Integer::sum);
                            });
                }
            }
        }
        List<Map.Entry<Long, int[]>> ranked = evidence.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<Long, int[]> e) -> e.getValue()[0] + 2 * e.getValue()[1]).reversed())
                .limit(3).toList();
        List<Match> result = new ArrayList<>();
        for (Map.Entry<Long, int[]> e : ranked) {
            CodeModule m = moduleById.get(e.getKey());
            result.add(moduleMatch(m));
            List<String> where = new ArrayList<>();
            if (e.getValue()[0] > 0) {
                where.add(e.getValue()[0] + " 个文件");
            }
            if (e.getValue()[1] > 0) {
                where.add(e.getValue()[1] + " 条提交说明");
            }
            notes.add("「" + phrase + "」出现在 " + m.qualifiedName() + " 的 " + String.join("和 ", where) + "里。");
        }
        if (!ranked.isEmpty()) {
            CodeModule top = moduleById.get(ranked.getFirst().getKey());
            Map<String, Integer> byAuthor = writers.getOrDefault(top.id(), Map.of());
            mainAuthors(byAuthor)
                    .forEach(e -> people.byEmail(projectId, e.getKey()).ifPresent(p -> extraOwners.add(new Owner(
                            top.qualifiedName(), top.qualifiedName(), p.id(), p.displayName(), p.primaryEmail(), "CODE_AUTHOR",
                            (double) e.getValue(), null, Map.of("text", phrase, "commits", e.getValue())))));
        }
        return result;
    }

    /**
     * Authors with most commits first, leaving out people who touched the code only in passing (under a third of the
     * top author's commits): someone with one fix in a file is a worse person to ask than the module's maintainer.
     */
    private static java.util.stream.Stream<Map.Entry<String, Integer>> mainAuthors(Map<String, Integer> commitsByAuthor) {
        int top = commitsByAuthor.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        return commitsByAuthor.entrySet().stream().filter(e -> e.getValue() * 3 >= top)
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed());
    }

    private static final int FILE_HISTORY = 50;
    private static final int TEXT_FILES_WITH_AUTHORS = 10;

    /** The people who wrote the file the question pointed at (a class name, an API, a stack trace), most commits first. */
    private List<Owner> fileAuthors(long projectId, Match file) {
        String path = file.target().path();
        String name = path.substring(path.lastIndexOf('/') + 1);
        Map<String, Integer> byAuthor = new LinkedHashMap<>();
        for (GitReader.PathCommit c : reader.history(file.repository(), path, FILE_HISTORY, false)) {
            byAuthor.merge(c.authorEmail(), 1, Integer::sum);
        }
        String module = file.modules().isEmpty() ? null : file.modules().getFirst().qualifiedName();
        List<Owner> result = new ArrayList<>();
        mainAuthors(byAuthor)
                .forEach(e -> people.byEmail(projectId, e.getKey()).ifPresent(p -> result.add(new Owner(
                        file.target().label(), module, p.id(), p.displayName(), p.primaryEmail(), "CODE_AUTHOR",
                        (double) e.getValue(), null, Map.of("file", name, "commits", e.getValue())))));
        return result;
    }

    /** Business words the team taught the glossary ("汇率报价" → payments:fx-quote). */
    private List<Match> matchGlossary(long projectId, String question, List<Feature> all, List<CodeModule> modules,
                                      Map<Long, FeatureDetail> details, List<String> notes) {
        List<Match> result = new ArrayList<>();
        Map<Long, CodeModule> moduleById = modules.stream().collect(Collectors.toMap(CodeModule::id, m -> m));
        Map<Long, Feature> featureById = all.stream().collect(Collectors.toMap(Feature::id, f -> f));
        for (GlossaryService.Term t : glossary.occurringIn(projectId, question)) {
            if (t.moduleId() != null && moduleById.containsKey(t.moduleId())) {
                result.add(moduleMatch(moduleById.get(t.moduleId())));
            } else if (t.featureId() != null && featureById.containsKey(t.featureId())) {
                Feature f = featureById.get(t.featureId());
                FeatureDetail d = details.computeIfAbsent(f.id(), id -> features.detail(f));
                List<CodeModule> mods = d.modules().stream().filter(m -> m.confirmation() != Confirmation.REJECTED)
                        .map(m -> moduleById.get(m.moduleId())).filter(Objects::nonNull).toList();
                result.add(new Match(new Target(TargetKind.FEATURE, f.key() + " " + f.name(), f.key(), null, null,
                        mods.stream().map(CodeModule::qualifiedName).toList()), f, null, mods));
            } else {
                continue;
            }
            notes.add("业务词表：「" + t.term() + "」对应 " + t.target());
        }
        return result;
    }

    private static Match moduleMatch(CodeModule m) {
        return new Match(new Target(TargetKind.MODULE, m.qualifiedName(), null, m.repositoryName(), m.path(),
                List.of(m.qualifiedName())), null, null, List.of(m));
    }

    private static Match fileMatch(CodeRepository repo, String path, List<CodeModule> modules) {
        Map<String, CodeModule> byPath = modules.stream().filter(m -> m.repositoryId() == repo.id())
                .collect(Collectors.toMap(CodeModule::path, m -> m, (a, b) -> a));
        CodeModule module = byPath.get(ModuleDetector.moduleFor(path, byPath.keySet()));
        List<CodeModule> mods = module == null ? List.of() : List.of(module);
        return new Match(new Target(TargetKind.FILE, repo.name() + ":" + path, null, repo.name(), path,
                mods.stream().map(CodeModule::qualifiedName).toList()), null, repo, mods);
    }

    // --- who to message -------------------------------------------------------------------------------------------

    private List<FeatureInfo> featureInfo(Match first, List<Feature> all, Map<Long, FeatureDetail> details,
                                          Map<Long, Person> personById) {
        if (first.feature() != null) {
            return List.of(info(first.feature(), personById));
        }
        Set<Long> moduleIds = first.modules().stream().map(CodeModule::id).collect(Collectors.toSet());
        if (moduleIds.isEmpty()) {
            return List.of();
        }
        List<FeatureInfo> result = new ArrayList<>();
        for (Feature f : all) {
            if (f.status() == io.featureintel.feature.FeatureStatus.ARCHIVED) {
                continue;
            }
            FeatureDetail d = details.computeIfAbsent(f.id(), id -> features.detail(f));
            if (d.modules().stream().anyMatch(l -> l.confirmation() != Confirmation.REJECTED && moduleIds.contains(l.moduleId()))) {
                result.add(info(f, personById));
            }
        }
        return result.stream().limit(3).toList();
    }

    private static FeatureInfo info(Feature f, Map<Long, Person> personById) {
        Person owner = f.ownerPersonId() == null ? null : personById.get(f.ownerPersonId());
        return new FeatureInfo(f.key(), f.name(), f.description(), f.status().name(), owner == null ? null : owner.displayName());
    }

    private static final List<String> CONTACT_ORDER_FOR_CODE = List.of("TICKET_AUTHOR", "CODE_AUTHOR", "MAINTAINER", "FEATURE_OWNER",
            "CODEOWNER", "CONTRIBUTOR", "RECENT_MODIFIER");
    private static final List<String> CONTACT_ORDER_FOR_FEATURE = List.of("FEATURE_OWNER", "TICKET_AUTHOR", "CODE_AUTHOR", "MAINTAINER",
            "CODEOWNER", "CONTRIBUTOR", "RECENT_MODIFIER");

    /**
     * A primary and a backup person for the first target. For a feature, its owner comes first; for code, the person
     * who worked on the ticket, then the module's maintainer, then the owner of the feature built on it.
     */
    private List<LookupResult.Contact> contacts(Match first, List<Owner> owners, List<FeatureInfo> featureInfo,
                                                List<Feature> all, Map<Long, Person> personById) {
        String label = first.target().label();
        List<Owner> candidates = new ArrayList<>(owners.stream()
                .filter(o -> o.target().equals(label) || o.role().equals("TICKET_AUTHOR")).toList());
        if (first.feature() == null) {
            for (FeatureInfo fi : featureInfo) {
                all.stream().filter(f -> f.key().equals(fi.key()) && f.ownerPersonId() != null).findFirst()
                        .map(f -> personById.get(f.ownerPersonId())).ifPresent(p -> candidates.add(new Owner(label, null,
                                p.id(), p.displayName(), p.primaryEmail(), "FEATURE_OWNER", null, null,
                                Map.of("feature", fi.key() + " " + fi.name()))));
            }
        }
        List<String> order = first.feature() != null ? CONTACT_ORDER_FOR_FEATURE : CONTACT_ORDER_FOR_CODE;
        candidates.sort(Comparator.comparingInt((Owner o) -> order.contains(o.role()) ? order.indexOf(o.role()) : order.size())
                .thenComparing(o -> o.score() == null ? 0 : -o.score()));
        List<LookupResult.Contact> result = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (Owner o : candidates) {
            Person p = personById.get(o.personId());
            if (p == null || !seen.add(p.id())) {
                continue;
            }
            io.featureintel.people.Contact c = people.contact(p);
            result.add(new LookupResult.Contact(p.id(), p.displayName(), o.role(), reason(o, first), c.email(), c.chatName(),
                    c.chatHandle(), c.chatUrl()));
            if (result.size() == 2) {
                break;
            }
        }
        return result;
    }

    private static String reason(Owner o, Match first) {
        Map<String, Object> ev = o.evidence() == null ? Map.of() : o.evidence();
        String where = o.module() != null ? o.module().substring(o.module().indexOf(':') + 1) : first.target().label();
        return switch (o.role()) {
            case "FEATURE_OWNER" -> ev.containsKey("feature") ? "负责 Feature " + ev.get("feature")
                    : "Feature 负责人" + ("CONFIRMED".equals(o.confirmation()) ? "（已确认）" : "（按提交推断）");
            case "TICKET_AUTHOR" -> "做过工单 " + ev.get("ticket") + "（" + ev.get("commits") + " 条提交）";
            case "CODE_AUTHOR" -> ev.containsKey("file") ? "写的 " + ev.get("file") + "（" + ev.get("commits") + " 次提交）"
                    : "写了「" + ev.get("text") + "」相关的代码（" + ev.get("commits") + " 次提交）";
            case "MAINTAINER" -> where + " 的主要维护人" + (ev.get("commits") == null ? "" : "（" + ev.get("commits") + " 次提交）");
            case "CODEOWNER" -> "CODEOWNERS 里写的 " + where + " 负责人";
            case "CONTRIBUTOR" -> "经常修改 " + where;
            case "RECENT_MODIFIER" -> "最近改过 " + where;
            default -> where;
        };
    }

    // --- matching -------------------------------------------------------------------------------------------------

    private Hits matchFeatures(String question, List<String> terms, List<Feature> all, List<CodeModule> modules,
                               Map<Long, FeatureDetail> details) {
        Map<Long, CodeModule> moduleById = modules.stream().collect(Collectors.toMap(CodeModule::id, m -> m));
        List<Match> exact = new ArrayList<>();
        List<Match> partial = new ArrayList<>();
        for (Feature f : all) {
            boolean isExact = terms.stream().anyMatch(t -> t.equalsIgnoreCase(f.key()) || t.equalsIgnoreCase(f.name()))
                    || (f.name().length() >= 2 && question.contains(f.name()));
            boolean hit = isExact || terms.stream().anyMatch(t -> t.length() >= 2
                    && (f.name().toLowerCase(Locale.ROOT).contains(t.toLowerCase(Locale.ROOT))
                    || (f.description() != null && f.description().toLowerCase(Locale.ROOT).contains(t.toLowerCase(Locale.ROOT)))));
            if (!hit) {
                continue;
            }
            FeatureDetail d = details.computeIfAbsent(f.id(), id -> features.detail(f));
            List<CodeModule> mods = d.modules().stream().filter(m -> m.confirmation() != Confirmation.REJECTED)
                    .map(m -> moduleById.get(m.moduleId())).filter(Objects::nonNull).toList();
            (isExact ? exact : partial).add(new Match(new Target(TargetKind.FEATURE, f.key() + " " + f.name(), f.key(), null, null,
                    mods.stream().map(CodeModule::qualifiedName).toList()), f, null, mods));
        }
        return new Hits(exact, partial);
    }

    private Hits matchModules(List<String> terms, List<CodeModule> modules) {
        List<Match> exact = new ArrayList<>();
        List<Match> partial = new ArrayList<>();
        for (CodeModule m : modules) {
            boolean isExact = terms.stream().anyMatch(t -> t.equalsIgnoreCase(m.name()) || t.equalsIgnoreCase(m.path())
                    || t.equalsIgnoreCase(m.qualifiedName()));
            boolean isPartial = !isExact && terms.stream().anyMatch(t -> t.length() >= 3
                    && m.qualifiedName().toLowerCase(Locale.ROOT).contains(t.toLowerCase(Locale.ROOT)));
            if (isExact || isPartial) {
                Match match = new Match(new Target(TargetKind.MODULE, m.qualifiedName(), null, m.repositoryName(),
                        m.path(), List.of(m.qualifiedName())), null, null, List.of(m));
                (isExact ? exact : partial).add(match);
            }
        }
        return new Hits(exact, partial);
    }

    private Hits matchFiles(List<String> terms, List<CodeRepository> repositories, List<CodeModule> modules) {
        Map<Long, List<CodeModule>> modulesByRepo = modules.stream().collect(Collectors.groupingBy(CodeModule::repositoryId));
        List<Match> exact = new ArrayList<>();
        List<Match> partial = new ArrayList<>();
        for (CodeRepository repo : repositories) {
            List<CodeModule> repoModules = modulesByRepo.getOrDefault(repo.id(), List.of());
            Map<String, CodeModule> byPath = repoModules.stream().collect(Collectors.toMap(CodeModule::path, m -> m, (a, b) -> a));
            for (String path : reader.files(repo)) {
                String fileName = path.substring(path.lastIndexOf('/') + 1);
                String base = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;
                boolean isExact = terms.stream().anyMatch(t -> t.equalsIgnoreCase(base) || t.equalsIgnoreCase(fileName)
                        || t.equalsIgnoreCase(path));
                boolean isPartial = !isExact && terms.stream().anyMatch(t -> t.contains("/") && path.endsWith(t));
                if (!isExact && !isPartial) {
                    continue;
                }
                String modulePath = ModuleDetector.moduleFor(path, byPath.keySet());
                CodeModule module = modulePath == null ? null : byPath.get(modulePath);
                List<CodeModule> mods = module == null ? List.of() : List.of(module);
                Match match = new Match(new Target(TargetKind.FILE, repo.name() + ":" + path, null, repo.name(), path,
                        mods.stream().map(CodeModule::qualifiedName).toList()), null, repo, mods);
                (isExact ? exact : partial).add(match);
            }
        }
        List<Match> limitedExact = exact.stream().limit(MAX_FILES).toList();
        return new Hits(limitedExact, partial.stream().limit(Math.max(0, MAX_FILES - limitedExact.size())).toList());
    }

    private static List<Match> dedupe(List<Match> matches) {
        Map<String, Match> seen = new LinkedHashMap<>();
        for (Match m : matches) {
            seen.putIfAbsent(m.target().kind() + "|" + m.target().label(), m);
        }
        return List.copyOf(seen.values());
    }

    // --- evidence -------------------------------------------------------------------------------------------------

    private List<Owner> owners(List<Match> targets, Map<Long, Person> personById) {
        List<Owner> result = new ArrayList<>();
        for (Match m : targets) {
            String label = m.target().label();
            if (m.feature() != null && m.feature().ownerPersonId() != null) {
                Person p = personById.get(m.feature().ownerPersonId());
                if (p != null) {
                    result.add(new Owner(label, null, p.id(), p.displayName(), p.primaryEmail(), "FEATURE_OWNER", null,
                            m.feature().ownerConfirmation() == null ? null : m.feature().ownerConfirmation().name(),
                            Map.of("source", m.feature().ownerSource() == null ? "MANUAL" : m.feature().ownerSource().name())));
                }
            }
            Map<Long, CodeModule> byId = m.modules().stream().collect(Collectors.toMap(CodeModule::id, x -> x, (a, b) -> a));
            List<ModuleOwnership> rows = ownership.forModules(byId.keySet()).stream()
                    .filter(o -> o.confirmation() != Confirmation.REJECTED && OWNER_ROLES.contains(o.role()))
                    .sorted(Comparator.comparing((ModuleOwnership o) -> byId.get(o.moduleId()).qualifiedName())
                            .thenComparing(o -> OWNER_ROLES.indexOf(o.role()))
                            .thenComparing(ModuleOwnership::score, Comparator.reverseOrder()))
                    .toList();
            Map<String, Integer> contributorsPerModule = new HashMap<>();
            for (ModuleOwnership o : rows) {
                String module = byId.get(o.moduleId()).qualifiedName();
                if (o.role() == OwnershipRole.CONTRIBUTOR && contributorsPerModule.merge(module, 1, Integer::sum) > 2) {
                    continue;
                }
                Person p = personById.get(o.personId());
                if (p == null) {
                    continue;
                }
                result.add(new Owner(label, module, p.id(), p.displayName(), p.primaryEmail(), o.role().name(), o.score(),
                        o.confirmation().name(), o.evidence()));
            }
        }
        return result;
    }

    private List<RecentChange> recentChanges(List<Match> targets, long projectId) {
        Map<String, CodeRepository> repoByName = git.repositories(projectId).stream()
                .collect(Collectors.toMap(CodeRepository::name, r -> r, (a, b) -> a));
        List<RecentChange> result = new ArrayList<>();
        for (Match m : targets) {
            List<RecentChange> forTarget = new ArrayList<>();
            if (m.target().kind() == TargetKind.FILE) {
                forTarget.addAll(history(m.target().label(), m.repository(), m.target().path()));
            } else {
                for (CodeModule mod : m.modules()) {
                    CodeRepository repo = repoByName.get(mod.repositoryName());
                    if (repo != null) {
                        forTarget.addAll(history(m.target().label(), repo, mod.path().equals(".") ? "" : mod.path()));
                    }
                }
            }
            forTarget.sort(Comparator.comparing(RecentChange::committedAt).reversed());
            forTarget.stream().limit(RECENT_PER_TARGET).forEach(result::add);
        }
        return result.stream().map(r -> withPerson(r, projectId)).toList();
    }

    private List<RecentChange> history(String target, CodeRepository repo, String path) {
        return reader.history(repo, path, RECENT_PER_TARGET, false).stream()
                .map(c -> new RecentChange(target, repo.name(), path, c.sha(), c.authorName(), c.authorEmail(), null,
                        c.committedAt(), c.title()))
                .toList();
    }

    private RecentChange withPerson(RecentChange r, long projectId) {
        Long personId = people.byEmail(projectId, r.authorEmail()).map(Person::id).orElse(null);
        return new RecentChange(r.target(), r.repository(), r.path(), r.sha(), r.authorName(), r.authorEmail(), personId,
                r.committedAt(), r.title());
    }

    private List<Dependent> dependents(List<Match> targets, List<Feature> all, Map<Long, FeatureDetail> details,
                                       Map<Long, Person> personById) {
        Map<String, Feature> byKey = all.stream().collect(Collectors.toMap(Feature::key, f -> f));
        List<Dependent> result = new ArrayList<>();
        for (Match m : targets) {
            String label = m.target().label();
            if (m.feature() != null) {
                FeatureDetail d = details.computeIfAbsent(m.feature().id(), id -> features.detail(m.feature()));
                for (FeatureDetail.DependencyLink link : d.dependedBy()) {
                    if (link.confirmation() != Confirmation.REJECTED) {
                        result.add(dependent(label, byKey.get(link.featureKey()), link, "DEPENDS_ON_TARGET", null, personById));
                    }
                }
                for (FeatureDetail.DependencyLink link : d.dependsOn()) {
                    if (link.confirmation() != Confirmation.REJECTED) {
                        result.add(dependent(label, byKey.get(link.featureKey()), link, "TARGET_DEPENDS_ON", null, personById));
                    }
                }
            } else {
                Set<Long> moduleIds = m.modules().stream().map(CodeModule::id).collect(Collectors.toSet());
                for (Feature f : all) {
                    FeatureDetail d = details.computeIfAbsent(f.id(), id -> features.detail(f));
                    for (FeatureDetail.ModuleLink link : d.modules()) {
                        if (link.confirmation() != Confirmation.REJECTED && moduleIds.contains(link.moduleId())) {
                            Person owner = f.ownerPersonId() == null ? null : personById.get(f.ownerPersonId());
                            result.add(new Dependent(label, f.key(), f.name(), owner == null ? null : owner.displayName(),
                                    "USES_MODULE", link.repositoryName() + ":" + link.path(), link.confirmation().name()));
                        }
                    }
                }
            }
        }
        return result;
    }

    private static Dependent dependent(String target, Feature f, FeatureDetail.DependencyLink link, String relation,
                                       String via, Map<Long, Person> personById) {
        Person owner = f == null || f.ownerPersonId() == null ? null : personById.get(f.ownerPersonId());
        return new Dependent(target, link.featureKey(), link.featureName(), owner == null ? null : owner.displayName(),
                relation, via, link.confirmation().name());
    }

    // --- answer ---------------------------------------------------------------------------------------------------

    /** One plain sentence for the first target; the lists carry the rest. */
    private static String answer(Intent intent, Match first, List<Owner> owners, List<RecentChange> recent, List<Dependent> dependents) {
        String label = first.target().label();
        List<Owner> mine = owners.stream().filter(o -> o.target().equals(label)).toList();
        List<RecentChange> myRecent = recent.stream().filter(r -> r.target().equals(label)).toList();
        List<Dependent> myDeps = dependents.stream().filter(d -> d.target().equals(label)).toList();
        // A file's full label ("repo:long/path/File.java") reads badly in a sentence; the target list shows the path.
        String spoken = first.target().kind() == TargetKind.FILE
                ? first.target().path().substring(first.target().path().lastIndexOf('/') + 1) : label;
        return switch (intent) {
            case OWNER -> ownerSentence(spoken, mine);
            case RECENT -> recentSentence(spoken, myRecent);
            case DEPENDENTS -> dependentSentence(first, spoken, myDeps);
            case OVERVIEW -> ownerSentence(spoken, mine) + " " + recentSentence(spoken, myRecent);
        };
    }

    private static String ownerSentence(String label, List<Owner> owners) {
        Optional<Owner> featureOwner = owners.stream().filter(o -> o.role().equals("FEATURE_OWNER")).findFirst();
        Optional<Owner> maintainer = owners.stream().filter(o -> o.role().equals("MAINTAINER")).findFirst();
        List<String> codeowners = owners.stream().filter(o -> o.role().equals("CODEOWNER")).map(Owner::name).distinct().toList();
        StringBuilder sb = new StringBuilder();
        if (featureOwner.isPresent()) {
            sb.append(label).append(" 的负责人是 ").append(featureOwner.get().name())
                    .append("CONFIRMED".equals(featureOwner.get().confirmation()) ? "（已确认）" : "（推断，待确认）").append("。");
        }
        if (maintainer.isPresent()) {
            Owner m = maintainer.get();
            Object commits = m.evidence() == null ? null : m.evidence().get("commits");
            sb.append(featureOwner.isPresent() ? "代码上主要由 " : label + " 主要由 ").append(m.name()).append(" 维护")
                    .append(commits == null ? "" : "（" + commits + " 次提交）")
                    .append("CONFIRMED".equals(m.confirmation()) ? "，已确认" : "").append("。");
            if (!codeowners.isEmpty() && !codeowners.contains(m.name())) {
                sb.append("CODEOWNERS 写的是 ").append(String.join("、", codeowners)).append("，可能需要更新。");
            }
        } else if (!codeowners.isEmpty()) {
            sb.append("CODEOWNERS 写的是 ").append(String.join("、", codeowners)).append("。");
        }
        return sb.isEmpty() ? "还没有 " + label + " 的负责人信息，先扫描仓库或为它关联模块。" : sb.toString();
    }

    private static String recentSentence(String label, List<RecentChange> recent) {
        if (recent.isEmpty()) {
            return "参考分支上没有找到 " + label + " 的提交记录。";
        }
        RecentChange r = recent.getFirst();
        long people = recent.stream().map(RecentChange::authorEmail).distinct().count();
        return "最近一次修改是 " + r.authorName() + " 的「" + r.title() + "」（" + r.sha().substring(0, 7) + "）"
                + (people > 1 ? "，最近 " + recent.size() + " 次修改涉及 " + people + " 个人。" : "。");
    }

    private static String dependentSentence(Match first, String label, List<Dependent> deps) {
        List<String> downstream = deps.stream().filter(d -> !d.relation().equals("TARGET_DEPENDS_ON"))
                .map(d -> d.featureKey() + " " + d.featureName()).distinct().toList();
        List<String> upstream = deps.stream().filter(d -> d.relation().equals("TARGET_DEPENDS_ON"))
                .map(d -> d.featureKey() + " " + d.featureName()).distinct().toList();
        String verb = first.feature() != null ? "依赖 " : "使用 ";
        StringBuilder sb = new StringBuilder(downstream.isEmpty()
                ? "没有其他 Feature " + verb + label + "。"
                : verb + label + " 的有 " + String.join("、", downstream) + "。");
        if (!upstream.isEmpty()) {
            sb.append("它自己依赖 ").append(String.join("、", upstream)).append("。");
        }
        return sb.toString();
    }
}
