package io.featureintel.featuremap;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.Branch;
import io.featureintel.git.CodeModule;
import io.featureintel.git.GitQueries;
import io.featureintel.ownership.ModuleOwnership;
import io.featureintel.ownership.OwnershipRole;
import io.featureintel.ownership.OwnershipService;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.BusinessDomain;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.Confirmation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/** Assembles the project feature map: domains → features → owners / branches / dependencies, plus module ownership. */
@Service
public class FeatureMapService {

    private final ProjectService projects;
    private final PersonService people;
    private final GitQueries git;
    private final FeatureService features;
    private final OwnershipService ownership;

    FeatureMapService(ProjectService projects, PersonService people, GitQueries git, FeatureService features,
                      OwnershipService ownership) {
        this.projects = projects;
        this.people = people;
        this.git = git;
        this.features = features;
        this.ownership = ownership;
    }

    @Transactional(readOnly = true)
    public FeatureMapView build(String projectKey) {
        Project project = projects.getByKey(projectKey);
        Map<Long, Person> persons = people.byId(project.id());
        List<Feature> all = features.list(project.id());
        List<FeatureDetail> details = all.stream().map(features::detail).toList();

        Map<Long, List<String>> featuresByModule = new HashMap<>();
        List<FeatureMapView.FeatureCard> cards = new ArrayList<>();
        for (FeatureDetail d : details) {
            Feature f = d.feature();
            List<FeatureDetail.ModuleLink> modules = d.modules().stream().filter(m -> m.confirmation() != Confirmation.REJECTED).toList();
            modules.forEach(m -> featuresByModule.computeIfAbsent(m.moduleId(), k -> new ArrayList<>()).add(f.key()));
            FeatureMapView.OwnerRef owner = f.ownerPersonId() == null ? null
                    : new FeatureMapView.OwnerRef(ref(persons.get(f.ownerPersonId())), f.ownerSource(), f.ownerConfirmation());
            cards.add(new FeatureMapView.FeatureCard(f.key(), f.name(), f.description(), f.status(), f.confirmation(), owner,
                    d.branches().stream().filter(b -> b.confirmation() != Confirmation.REJECTED)
                            .map(b -> new FeatureMapView.BranchRef(b.repositoryName(), b.branchName(), b.kind(), b.exclusiveCommits(), b.deleted()))
                            .toList(),
                    modules.stream().map(m -> m.repositoryName() + ":" + m.path()).toList(),
                    d.dependsOn().stream().map(FeatureDetail.DependencyLink::featureKey).toList(),
                    d.dependedBy().stream().map(FeatureDetail.DependencyLink::featureKey).toList(), null));
        }

        List<FeatureMapView.Domain> domains = new ArrayList<>();
        Map<String, Feature> byKey = all.stream().collect(Collectors.toMap(Feature::key, f -> f));
        for (BusinessDomain domain : projects.domains(project.id())) {
            domains.add(new FeatureMapView.Domain(domain.id(), domain.name(), cards.stream()
                    .filter(c -> Objects.equals(byKey.get(c.key()).domainId(), domain.id())).toList()));
        }
        List<FeatureMapView.FeatureCard> unassigned = new ArrayList<>();
        for (FeatureMapView.FeatureCard c : cards) {
            if (byKey.get(c.key()).domainId() != null) {
                continue;
            }
            Inference guess = inferDomain(c, cards, byKey);
            if (guess == null) {
                unassigned.add(c);
                continue;
            }
            for (int i = 0; i < domains.size(); i++) {
                FeatureMapView.Domain d = domains.get(i);
                if (Objects.equals(d.id(), guess.domainId())) {
                    List<FeatureMapView.FeatureCard> withIt = new ArrayList<>(d.features());
                    withIt.add(c.inferred(guess.hint()));
                    domains.set(i, new FeatureMapView.Domain(d.id(), d.name(), withIt));
                }
            }
        }
        if (!unassigned.isEmpty()) {
            domains.add(new FeatureMapView.Domain(null, "未归类", unassigned));
        }

        List<CodeModule> modules = git.modules(project.id());
        Map<Long, List<ModuleOwnership>> ownershipByModule = ownership.forProject(project.id()).stream()
                .collect(Collectors.groupingBy(ModuleOwnership::moduleId));
        Set<Long> reposWithModules = modules.stream().filter(m -> !m.path().equals(".")).map(CodeModule::repositoryId)
                .collect(Collectors.toSet());
        List<FeatureMapView.ModuleCard> moduleCards = new ArrayList<>();
        int unconfirmed = 0;
        for (CodeModule m : modules) {
            // The root of a repository with real modules only holds README and build files: not something to own.
            if (m.path().equals(".") && (!ownershipByModule.containsKey(m.id()) || reposWithModules.contains(m.repositoryId()))) {
                continue;
            }
            List<ModuleOwnership> os = ownershipByModule.getOrDefault(m.id(), List.of());
            List<ModuleOwnership> maintainers = os.stream()
                    .filter(o -> o.role() == OwnershipRole.MAINTAINER && o.confirmation() != Confirmation.REJECTED)
                    .sorted(Comparator.comparing((ModuleOwnership o) -> o.confirmation() != Confirmation.CONFIRMED)
                            .thenComparing(ModuleOwnership::score, Comparator.reverseOrder()))
                    .toList();
            FeatureMapView.OwnershipRef maintainer = maintainers.isEmpty() ? null : ownershipRef(maintainers.getFirst(), persons);
            if (maintainer != null && maintainer.confirmation() != Confirmation.CONFIRMED) {
                unconfirmed++;
            }
            moduleCards.add(new FeatureMapView.ModuleCard(m.id(), m.repositoryName(), m.path(), m.name(), maintainer,
                    pick(os, OwnershipRole.CODEOWNER, persons),
                    pick(os, OwnershipRole.RECENT_MODIFIER, persons).stream().findFirst().orElse(null),
                    pick(os, OwnershipRole.REVIEWER, persons).stream().findFirst().orElse(null),
                    os.stream().filter(o -> o.role() == OwnershipRole.CONTRIBUTOR)
                            .sorted(Comparator.comparing(ModuleOwnership::score).reversed()).limit(3)
                            .map(o -> ownershipRef(o, persons)).toList(),
                    os.stream().filter(o -> o.confirmation() == Confirmation.REJECTED).map(o -> ownershipRef(o, persons)).toList(),
                    featuresByModule.getOrDefault(m.id(), List.of())));
        }

        List<Branch> branches = git.branchesOfProject(project.id());
        unconfirmed += (int) all.stream().filter(f -> f.ownerPersonId() != null && f.ownerConfirmation() != Confirmation.CONFIRMED).count();
        FeatureMapView.Stats stats = new FeatureMapView.Stats(git.repositories(project.id()).size(),
                (int) branches.stream().filter(b -> !b.deleted()).count(), all.size(),
                (int) all.stream().filter(f -> f.status() == FeatureStatus.DRAFT).count(),
                moduleCards.size(), persons.size(), unconfirmed);

        return new FeatureMapView(new FeatureMapView.ProjectInfo(project.key(), project.name(), project.description()),
                stats, domains, moduleCards, persons.values().stream().map(FeatureMapService::ref).toList());
    }

    private record Inference(long domainId, String hint) {
    }

    /**
     * A domain for a feature nobody classified: the one whose features share the most modules and dependencies with
     * it. Nothing is guessed on a tie or when nothing is shared; the hint names the evidence.
     */
    private static Inference inferDomain(FeatureMapView.FeatureCard card, List<FeatureMapView.FeatureCard> cards,
                                         Map<String, Feature> byKey) {
        Map<Long, Integer> score = new HashMap<>();
        Map<Long, Set<String>> evidence = new HashMap<>();
        for (FeatureMapView.FeatureCard other : cards) {
            Long domainId = byKey.get(other.key()).domainId();
            if (domainId == null || other.key().equals(card.key())) {
                continue;
            }
            List<String> shared = other.modules().stream().filter(card.modules()::contains).toList();
            boolean linked = card.dependsOn().contains(other.key()) || card.dependedBy().contains(other.key());
            int points = shared.size() + (linked ? 1 : 0);
            if (points == 0) {
                continue;
            }
            score.merge(domainId, points, Integer::sum);
            evidence.computeIfAbsent(domainId, k -> new TreeSet<>()).add(other.key()
                    + (shared.isEmpty() ? " 有依赖关系" : " 共用 " + String.join("、", shared)));
        }
        if (score.isEmpty()) {
            return null;
        }
        int best = Collections.max(score.values());
        List<Long> top = score.entrySet().stream().filter(e -> e.getValue() == best).map(Map.Entry::getKey).toList();
        if (top.size() > 1) {
            return null;
        }
        long domainId = top.getFirst();
        return new Inference(domainId, "未设置业务域，按关联推断：" + String.join("；", evidence.get(domainId)));
    }

    private static List<FeatureMapView.OwnershipRef> pick(List<ModuleOwnership> os, OwnershipRole role, Map<Long, Person> persons) {
        return os.stream().filter(o -> o.role() == role && o.confirmation() != Confirmation.REJECTED)
                .map(o -> ownershipRef(o, persons)).toList();
    }

    private static FeatureMapView.OwnershipRef ownershipRef(ModuleOwnership o, Map<Long, Person> persons) {
        return new FeatureMapView.OwnershipRef(o.id(), ref(persons.get(o.personId())), o.score(), o.source(), o.confirmation(), o.evidence());
    }

    private static FeatureMapView.PersonRef ref(Person p) {
        return p == null ? null : new FeatureMapView.PersonRef(p.id(), p.displayName(), p.primaryEmail());
    }
}
