package io.featureintel.knowledge;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeRepository;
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

    LookupService(ProjectService projects, FeatureService features, GitQueries git, GitReader reader,
                  OwnershipService ownership, PersonService people) {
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

    public LookupResult lookup(String projectKey, String question) {
        Project project = projects.getByKey(projectKey);
        LookupQuery query = LookupQuery.parse(question);
        if (query.terms().isEmpty()) {
            return new LookupResult(question, query.intent(), null, List.of(), List.of(), List.of(), List.of(),
                    List.of("说一个 Feature、模块、文件或类名，例如「谁负责 TradeLedgerService」「最近谁改了 limit」「谁依赖 FT-006」"));
        }

        List<CodeRepository> repositories = git.repositories(project.id());
        List<CodeModule> modules = git.modules(project.id());
        Map<Long, Person> personById = people.byId(project.id());
        List<Feature> allFeatures = features.list(project.id());
        Map<Long, FeatureDetail> details = new HashMap<>();

        List<Match> matches = new ArrayList<>();
        matches.addAll(matchFeatures(question, query.terms(), allFeatures, modules, details));
        matches.addAll(matchModules(query.terms(), modules));
        matches.addAll(matchFiles(query.terms(), repositories, modules));
        List<Match> unique = dedupe(matches);
        List<Match> targets = unique.stream().limit(MAX_TARGETS).toList();

        if (targets.isEmpty()) {
            return new LookupResult(question, query.intent(), null, List.of(), List.of(), List.of(), List.of(),
                    List.of("没有找到「" + String.join(" ", query.terms()) + "」。可以试试 Feature 编号（如 FT-003）、模块名（如 trade-ledger）或类名（如 TradeLedgerService）"));
        }

        List<Owner> owners = owners(targets, personById);
        List<RecentChange> recent = recentChanges(targets, project.id());
        List<Dependent> dependents = dependents(targets, allFeatures, details, personById);
        String answer = answer(query.intent(), targets.getFirst(), owners, recent, dependents);
        List<String> hints = unique.size() > 1
                ? List.of("「" + String.join(" ", query.terms()) + "」匹配到 " + unique.size() + " 个对象，上面的回答针对第一个："
                + targets.getFirst().target().label())
                : List.of();
        return new LookupResult(question, query.intent(), answer, targets.stream().map(Match::target).toList(),
                owners, recent, dependents, hints);
    }

    // --- matching -------------------------------------------------------------------------------------------------

    private List<Match> matchFeatures(String question, List<String> terms, List<Feature> all, List<CodeModule> modules,
                                      Map<Long, FeatureDetail> details) {
        Map<Long, CodeModule> moduleById = modules.stream().collect(Collectors.toMap(CodeModule::id, m -> m));
        List<Match> result = new ArrayList<>();
        for (Feature f : all) {
            boolean hit = terms.stream().anyMatch(t -> t.equalsIgnoreCase(f.key())
                    || (t.length() >= 2 && f.name().contains(t)))
                    || (f.name().length() >= 2 && question.contains(f.name()));
            if (!hit) {
                continue;
            }
            FeatureDetail d = details.computeIfAbsent(f.id(), id -> features.detail(f));
            List<CodeModule> mods = d.modules().stream().filter(m -> m.confirmation() != Confirmation.REJECTED)
                    .map(m -> moduleById.get(m.moduleId())).filter(Objects::nonNull).toList();
            result.add(new Match(new Target(TargetKind.FEATURE, f.key() + " " + f.name(), f.key(), null, null,
                    mods.stream().map(CodeModule::qualifiedName).toList()), f, null, mods));
        }
        return result;
    }

    private List<Match> matchModules(List<String> terms, List<CodeModule> modules) {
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
        exact.addAll(partial);
        return exact;
    }

    private List<Match> matchFiles(List<String> terms, List<CodeRepository> repositories, List<CodeModule> modules) {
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
        exact.addAll(partial);
        return exact.stream().limit(MAX_FILES).toList();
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
