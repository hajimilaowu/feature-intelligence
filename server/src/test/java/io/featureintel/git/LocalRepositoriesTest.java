package io.featureintel.git;

import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.support.IntegrationTest;
import io.featureintel.support.TestRepo;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.transport.URIish;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** One person's own computer: finding clones, and noticing colleagues' merges without pulling. */
@TestPropertySource(properties = {"fi.local=true", "fi.git.auto-fetch=true"})
class LocalRepositoriesTest extends IntegrationTest {

    @Autowired ProjectService projects;
    @Autowired RepositoryService repositories;
    @Autowired ScanService scans;
    @Autowired GitQueries queries;
    @Autowired GitReader reader;
    @Autowired LocalRepositoryFinder finder;

    @TempDir Path tmp;
    String project;

    @BeforeEach
    void setUp() {
        project = "l-" + UUID.randomUUID().toString().substring(0, 8);
        projects.create(project, "Local", null);
    }

    private String head(long repositoryId, String branch) {
        return queries.findBranch(repositoryId, branch).orElseThrow().headSha();
    }

    @Test
    void aColleaguesMergeIsNoticedWithoutPullingOrFetching() throws Exception {
        try (TestRepo team = TestRepo.init(tmp.resolve("team"))) {
            team.commit("alice", "ledger/A.java", "a", "init");
            Path mine = tmp.resolve("mine");
            try (Git clone = Git.cloneRepository().setURI(team.dir().toUri().toString()).setDirectory(mine.toFile()).call()) {
                CodeRepository repo = repositories.register(project, "mine", mine.toString(), List.of("main"));
                scans.scan(repo.id());
                String before = team.head("main");

                team.commit("bob", "ledger/B.java", "b", "FT-7 bob's change");
                scans.scan(repo.id());

                assertThat(head(repo.id(), "main")).isEqualTo(team.head("main"));
                assertThat(reader.files(queries.repository(repo.id()))).contains("ledger/B.java");
                // The clone itself is untouched: neither the branch nor origin/main moved.
                assertThat(clone.getRepository().resolve("refs/heads/main").getName()).isEqualTo(before);
                assertThat(clone.getRepository().resolve("refs/remotes/origin/main").getName()).isEqualTo(before);
            }
        }
    }

    @Test
    void theNewerSideWinsAndADivergedPersonalBranchStaysLocal() throws Exception {
        try (TestRepo team = TestRepo.init(tmp.resolve("team"))) {
            team.commit("alice", "a/A.java", "a", "init").checkout("feature/FT-1-x", true)
                    .commit("alice", "a/A.java", "x", "x").checkout("main", false);
            Path mine = tmp.resolve("mine");
            Git.cloneRepository().setURI(team.dir().toUri().toString()).setDirectory(mine.toFile()).call().close();
            try (TestRepo local = TestRepo.open(mine)) {
                CodeRepository repo = repositories.register(project, "mine", mine.toString(), List.of("main"));
                // Ahead of origin: work merged here and not pushed yet counts.
                local.commit("me", "a/Mine.java", "m", "mine");
                scans.scan(repo.id());
                assertThat(head(repo.id(), "main")).isEqualTo(local.head("refs/heads/main"));

                // Both sides moved: main follows the team, my own branch follows my clone.
                try (Git git = Git.open(mine.toFile())) {
                    git.branchCreate().setName("feature/FT-1-x").setStartPoint("refs/heads/main").call();
                }
                team.commit("bob", "a/B.java", "b", "bob");
                scans.scan(repo.id());
                assertThat(head(repo.id(), "main")).isEqualTo(team.head("main"));
                assertThat(head(repo.id(), "feature/FT-1-x")).isEqualTo(local.head("refs/heads/feature/FT-1-x"));
            }
        }
    }

    @Test
    void anUnreachableOriginDoesNotFailTheScan() throws Exception {
        try (TestRepo r = TestRepo.init(tmp.resolve("offline"))) {
            r.commit("me", "a/A.java", "a", "init");
            try (Git git = Git.open(r.dir().toFile())) {
                git.remoteAdd().setName("origin").setUri(new URIish(tmp.resolve("gone").toUri().toString())).call();
            }
            CodeRepository repo = repositories.register(project, "offline", r.dir().toString(), List.of("main"));
            assertThat(scans.scan(repo.id()).newCommits()).isEqualTo(1);
        }
    }

    @Test
    void oneBrokenRepositoryDoesNotStopTheOthersAndSaysWhy() throws Exception {
        try (TestRepo good = TestRepo.init(tmp.resolve("good")); TestRepo bad = TestRepo.init(tmp.resolve("bad"))) {
            good.commit("me", "a/A.java", "a", "init");
            bad.commit("me", "a/A.java", "a", "init");
            CodeRepository broken = repositories.register(project, "bad", bad.dir().toString(), List.of("main"));
            CodeRepository fine = repositories.register(project, "good", good.dir().toString(), List.of("main"));
            Path moved = Files.move(bad.dir(), tmp.resolve("moved"));

            List<ScanReport> reports = scans.scanProject(project);
            assertThat(reports).extracting(ScanReport::repositoryName).containsExactly("bad", "good");
            assertThat(reports.getFirst().error()).isNotBlank();
            assertThat(reports.getLast().error()).isNull();
            assertThat(queries.repository(broken.id()).lastScanError()).isNotBlank();
            assertThat(queries.repository(fine.id()).lastScannedAt()).isNotNull();

            Files.move(moved, bad.dir());
            scans.scan(broken.id());
            assertThat(queries.repository(broken.id()).lastScanError()).isNull();
        }
    }

    @Test
    void findsRepositoriesUnderAFolderWithTheirIntegrationBranch() throws Exception {
        Path own = tmp.resolve("own");
        try (TestRepo a = TestRepo.init(own.resolve("pay service")); TestRepo b = TestRepo.init(own.resolve("group/web"));
             TestRepo hidden = TestRepo.init(own.resolve("node_modules/dep"))) {
            a.commit("me", "a/A.java", "a", "init").checkout("develop", true);
            b.commit("me", "a/A.java", "a", "init");
            hidden.commit("me", "a/A.java", "a", "init");
            repositories.register(project, "pay service", a.dir().toString(), List.of("develop"));

            List<LocalRepositoryFinder.Found> found = finder.find("\"" + own + "\"");
            assertThat(found).extracting(LocalRepositoryFinder.Found::name).containsExactlyInAnyOrder("pay service", "web");
            assertThat(found).filteredOn(f -> f.name().equals("pay service")).singleElement().satisfies(f -> {
                assertThat(f.integrationBranches()).containsExactly("develop");
                assertThat(f.registeredIn()).isEqualTo(project);
            });
            assertThat(found).filteredOn(f -> f.name().equals("web")).singleElement().satisfies(f -> {
                assertThat(f.integrationBranches()).containsExactly("main");
                assertThat(f.registeredIn()).isNull();
            });
        }
        assertThatThrownBy(() -> finder.find("own")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> finder.find(tmp.resolve("nope").toString())).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aRepositoryNameCannotLeaveTheWorkspace() {
        assertThatThrownBy(() -> repositories.register(project, "..", "https://example.com/x.git", null))
                .isInstanceOf(BadRequestException.class);
    }
}
