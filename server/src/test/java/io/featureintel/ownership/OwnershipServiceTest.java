package io.featureintel.ownership;

import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanService;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.Confirmation;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OwnershipServiceTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired GitQueries git;
    @Autowired OwnershipService ownership;
    @Autowired PersonService people;

    @TempDir Path tmp;
    long projectId;
    CodeRepository repo;
    CodeModule limit;
    Path repoDir;

    @BeforeEach
    void setUp() throws Exception {
        String key = "o-" + UUID.randomUUID().toString().substring(0, 8);
        projectId = projects.create(key, "Ownership", null).id();
        repoDir = tmp.resolve("platform");
        try (TestRepo r = TestRepo.init(repoDir)) {
            // huang built the module long ago and is still the CODEOWNER; zhao has done the recent work.
            r.at(Instant.parse("2025-06-01T00:00:00Z"))
                    .commit("lead", ".github/CODEOWNERS", "/limit/ @huang", "codeowners")
                    .commit("huang", "limit/pom.xml", "<project/>", "init limit")
                    .checkout("develop", true)
                    .at(Instant.parse("2026-11-20T00:00:00Z"))
                    .commit("zhao", "limit/src/L.java", "0", "limit 0")
                    .commit("zhao", "limit/src/L.java", "a", "limit a\n\nReviewed-by: Lead <lead@test.local>")
                    .commit("zhao", "limit/src/L.java", "b", "limit b\n\nReviewed-by: Lead <lead@test.local>")
                    .commit("zhao", "limit/src/L.java", "c", "limit c");
            repo = repositories.register(key, "platform", r.dir().toString(), List.of("develop"));
        }
        scans.scan(repo.id());
        limit = git.modulesOfRepository(repo.id()).stream().filter(m -> m.path().equals("limit")).findFirst().orElseThrow();
    }

    private ModuleOwnership one(OwnershipRole role) {
        return ownership.forModules(List.of(limit.id())).stream()
                .filter(o -> o.role() == role && o.confirmation() != Confirmation.REJECTED).findFirst().orElseThrow();
    }

    private String email(ModuleOwnership o) {
        return people.get(o.personId()).primaryEmail();
    }

    @Test
    void separatesRolesWithEvidence() {
        assertThat(email(one(OwnershipRole.MAINTAINER))).isEqualTo("zhao@test.local");
        assertThat(email(one(OwnershipRole.CODEOWNER))).isEqualTo("huang@test.local");
        assertThat(email(one(OwnershipRole.RECENT_MODIFIER))).isEqualTo("zhao@test.local");
        assertThat(email(one(OwnershipRole.REVIEWER))).isEqualTo("lead@test.local");
        assertThat(one(OwnershipRole.MAINTAINER).evidence()).containsKeys("commits", "lastCommitSha", "components");
        assertThat(one(OwnershipRole.CODEOWNER).evidence()).containsKey("codeowners");
    }

    @Test
    void rejectionPicksNextCandidateAndSurvivesRescan() {
        ModuleOwnership inferred = one(OwnershipRole.MAINTAINER);
        ownership.reject(inferred.id());
        scans.scan(repo.id());
        assertThat(email(one(OwnershipRole.MAINTAINER))).isEqualTo("huang@test.local");
        assertThat(ownership.get(inferred.id()).confirmation()).isEqualTo(Confirmation.REJECTED);
    }

    @Test
    void confirmationAndManualAssignmentWin() {
        long huang = people.resolveOwnerReference(projectId, "@huang").orElseThrow().id();
        ModuleOwnership assigned = ownership.assignMaintainer(limit.id(), huang);
        assertThat(assigned.confirmation()).isEqualTo(Confirmation.CONFIRMED);
        scans.scan(repo.id());
        List<ModuleOwnership> maintainers = ownership.forModules(List.of(limit.id())).stream()
                .filter(o -> o.role() == OwnershipRole.MAINTAINER).toList();
        assertThat(maintainers).singleElement().satisfies(m -> {
            assertThat(m.personId()).isEqualTo(huang);
            assertThat(m.confirmation()).isEqualTo(Confirmation.CONFIRMED);
        });
    }

    @Test
    void personalBranchWorkDoesNotChangeOwnership() throws Exception {
        try (TestRepo r = TestRepo.open(repoDir)) {
            r.checkout("feature/FT-9-experiment", true)
                    .commit("eve", "limit/src/L.java", "x", "eve 1")
                    .commit("eve", "limit/src/L.java", "y", "eve 2");
        }
        scans.scan(repo.id());
        assertThat(ownership.forModules(List.of(limit.id())))
                .noneMatch(o -> email(o).equals("eve@test.local"));
        assertThat(email(one(OwnershipRole.RECENT_MODIFIER))).isEqualTo("zhao@test.local");
    }
}
