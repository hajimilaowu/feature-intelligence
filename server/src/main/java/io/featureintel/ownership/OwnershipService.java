package io.featureintel.ownership;

import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeownersParser;
import io.featureintel.git.CodeownersRule;
import io.featureintel.git.GitQueries;
import io.featureintel.git.RepositoryScanned;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.shared.*;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.*;

/**
 * Infers module ownership from CODEOWNERS, commit history and reviews, and records human
 * confirmations. Inference never overwrites CONFIRMED or REJECTED rows (ADR-0003).
 */
@Service
public class OwnershipService {

    static final double HALF_LIFE_DAYS = 180;

    private final JdbcClient jdbc;
    private final GitQueries git;
    private final PersonService people;
    private final Clock clock;

    OwnershipService(JdbcClient jdbc, GitQueries git, PersonService people, Optional<Clock> clock) {
        this.jdbc = jdbc;
        this.git = git;
        this.people = people;
        this.clock = clock.orElse(Clock.systemUTC());
    }

    @EventListener
    @org.springframework.core.annotation.Order(20)
    void on(RepositoryScanned event) {
        recompute(event.repositoryId());
    }

    @Transactional
    public void recompute(long repositoryId) {
        long projectId = git.repository(repositoryId).projectId();
        List<CodeModule> modules = git.modulesOfRepository(repositoryId);
        List<Long> moduleIds = modules.stream().map(CodeModule::id).toList();

        List<OwnershipScorer.Change> changes = git.moduleChanges(repositoryId).stream()
                .map(c -> new OwnershipScorer.Change(c.moduleId(), c.personId(), c.sha(), c.committedAt(), c.linesChanged())).toList();
        List<OwnershipScorer.Review> reviews = git.moduleReviews(repositoryId).stream()
                .map(r -> new OwnershipScorer.Review(r.moduleId(), r.reviewerPersonId(), r.sha(), r.committedAt())).toList();

        List<CodeownersRule> rules = git.codeowners(repositoryId);
        Map<Long, OwnershipScorer.CodeownersMatch> codeowners = new HashMap<>();
        for (CodeModule m : modules) {
            String probe = m.path().equals(".") ? "__probe__" : m.path() + "/__probe__";
            CodeownersParser.ownerRule(rules, probe).ifPresent(rule -> {
                List<Long> ids = new ArrayList<>();
                List<String> unresolved = new ArrayList<>();
                for (String ref : rule.owners()) {
                    people.resolveOwnerReference(projectId, ref).ifPresentOrElse(p -> ids.add(p.id()), () -> unresolved.add(ref));
                }
                codeowners.put(m.id(), new OwnershipScorer.CodeownersMatch(m.id(), rule.file(), rule.lineNo(), rule.pattern(), ids, unresolved));
            });
        }

        Map<Long, Set<Long>> rejected = new HashMap<>();
        Map<Long, Long> confirmed = new HashMap<>();
        for (ModuleOwnership o : forModules(moduleIds)) {
            if (o.role() == OwnershipRole.MAINTAINER && o.confirmation() == Confirmation.REJECTED) {
                rejected.computeIfAbsent(o.moduleId(), k -> new HashSet<>()).add(o.personId());
            }
            if (o.role() == OwnershipRole.MAINTAINER && o.confirmation() == Confirmation.CONFIRMED) {
                confirmed.put(o.moduleId(), o.personId());
            }
        }

        List<OwnershipScorer.Result> results = new OwnershipScorer(HALF_LIFE_DAYS, clock.instant())
                .score(moduleIds, changes, reviews, codeowners, rejected, confirmed);

        if (!moduleIds.isEmpty()) {
            jdbc.sql("delete from module_ownership where confirmation_status = 'INFERRED' and module_id in (:ids)")
                    .param("ids", moduleIds).update();
        }
        for (OwnershipScorer.Result r : results) {
            Source source = switch (r.role()) {
                case CODEOWNER -> Source.CODEOWNERS;
                case REVIEWER -> Source.REVIEW_TRAILER;
                default -> Source.COMMIT_HISTORY;
            };
            // Rows a human decided on (CONFIRMED / REJECTED) stay untouched; only their score/evidence refresh.
            jdbc.sql("""
                            insert into module_ownership(module_id, person_id, role, score, evidence, source, confirmation_status)
                            values (?, ?, ?, ?, ?, ?, 'INFERRED')
                            on conflict (module_id, person_id, role) do update set score = excluded.score,
                                evidence = excluded.evidence, updated_at = now()""")
                    .params(r.moduleId(), r.personId(), r.role().name(), r.score(), Json.write(r.evidence()), source.name())
                    .update();
        }
    }

    @Transactional
    public ModuleOwnership confirm(long ownershipId) {
        ModuleOwnership o = get(ownershipId);
        if (o.role() == OwnershipRole.MAINTAINER) {
            // Only one confirmed maintainer per module.
            jdbc.sql("""
                            update module_ownership set confirmation_status = 'INFERRED', updated_at = now(), version = version + 1
                            where module_id = ? and role = 'MAINTAINER' and confirmation_status = 'CONFIRMED' and id <> ?""")
                    .params(o.moduleId(), ownershipId).update();
        }
        setConfirmation(ownershipId, Confirmation.CONFIRMED);
        recompute(git.module(o.moduleId()).repositoryId());
        return get(ownershipId);
    }

    @Transactional
    public ModuleOwnership reject(long ownershipId) {
        ModuleOwnership o = get(ownershipId);
        setConfirmation(ownershipId, Confirmation.REJECTED);
        recompute(git.module(o.moduleId()).repositoryId());
        return get(ownershipId);
    }

    /** A human names the maintainer of a module directly. */
    @Transactional
    public ModuleOwnership assignMaintainer(long moduleId, long personId) {
        CodeModule module = git.module(moduleId);
        Person person = people.get(personId);
        if (person.projectId() != git.repository(module.repositoryId()).projectId()) {
            throw new BadRequestException("Person belongs to another project");
        }
        jdbc.sql("""
                        update module_ownership set confirmation_status = 'INFERRED', updated_at = now(), version = version + 1
                        where module_id = ? and role = 'MAINTAINER' and confirmation_status = 'CONFIRMED'""")
                .param(moduleId).update();
        jdbc.sql("""
                        insert into module_ownership(module_id, person_id, role, score, evidence, source, confirmation_status)
                        values (?, ?, 'MAINTAINER', 1, ?, 'MANUAL', 'CONFIRMED')
                        on conflict (module_id, person_id, role) do update set source = 'MANUAL', confirmation_status = 'CONFIRMED',
                            updated_at = now(), version = module_ownership.version + 1""")
                .params(moduleId, personId, Json.write(Map.of("assignedManually", true)))
                .update();
        recompute(module.repositoryId());
        return forModules(List.of(moduleId)).stream()
                .filter(o -> o.role() == OwnershipRole.MAINTAINER && o.personId() == personId).findFirst().orElseThrow();
    }

    public ModuleOwnership get(long id) {
        return jdbc.sql(SELECT + " where id = ?").param(id).query(OwnershipService::map).optional()
                .orElseThrow(() -> new NotFoundException("Ownership not found: " + id));
    }

    public List<ModuleOwnership> forModules(Collection<Long> moduleIds) {
        if (moduleIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(SELECT + " where module_id in (:ids) order by module_id, role, score desc")
                .param("ids", moduleIds).query(OwnershipService::map).list();
    }

    public List<ModuleOwnership> forProject(long projectId) {
        return forModules(git.modules(projectId).stream().map(CodeModule::id).toList());
    }

    private void setConfirmation(long id, Confirmation c) {
        jdbc.sql("update module_ownership set confirmation_status = ?, updated_at = now(), version = version + 1 where id = ?")
                .params(c.name(), id).update();
    }

    private static final String SELECT = """
            select id, module_id, person_id, role, score, evidence, source, confirmation_status, updated_at, version
            from module_ownership""";

    private static ModuleOwnership map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ModuleOwnership(rs.getLong("id"), rs.getLong("module_id"), rs.getLong("person_id"),
                OwnershipRole.valueOf(rs.getString("role")), rs.getDouble("score"), Json.readMap(rs.getString("evidence")),
                Source.valueOf(rs.getString("source")), Confirmation.valueOf(rs.getString("confirmation_status")),
                Sql.instant(rs, "updated_at"), rs.getLong("version"));
    }
}
