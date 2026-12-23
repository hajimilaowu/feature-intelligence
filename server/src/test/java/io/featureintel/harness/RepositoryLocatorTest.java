package io.featureintel.harness;

import io.featureintel.git.CodeRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RepositoryLocatorTest {

    static CodeRepository repo(long id, long project, String name, String location, String localPath) {
        return new CodeRepository(id, project, name, location, localPath, "develop", List.of("develop"), null, null);
    }

    @Test
    void remoteUrlsInDifferentFormsNormalizeToTheSameKey() {
        String expected = "git.example.internal/fintrade/trade-core";
        assertThat(RepositoryLocator.normalizeRemote("https://git.example.internal/fintrade/trade-core.git")).isEqualTo(expected);
        assertThat(RepositoryLocator.normalizeRemote("ssh://git@git.example.internal:2222/fintrade/trade-core.git")).isEqualTo(expected);
        assertThat(RepositoryLocator.normalizeRemote("git@git.example.internal:fintrade/Trade-Core.git")).isEqualTo(expected);
        assertThat(RepositoryLocator.normalizeRemote("https://jack@git.example.internal/fintrade/trade-core/")).isEqualTo(expected);
    }

    @Test
    void matchesByRemoteThenRootThenUniqueDirectoryName() {
        var byRemote = repo(1, 1, "trade-core", "git@git.example.internal:fintrade/trade-core.git", "/srv/fi/trade-core");
        var byPath = repo(2, 1, "treasury", "/srv/fi/treasury", "/srv/fi/treasury");
        var byName = repo(3, 1, "platform", "https://git.example.internal/fintrade/platform.git", "/srv/fi/mirror-platform");
        var repos = List.of(byRemote, byPath, byName);

        assertThat(RepositoryLocator.locate(repos, new HookRequest.Repo("/home/dev/work/tc",
                "https://git.example.internal/fintrade/trade-core.git", "develop", null))).containsExactly(byRemote);
        assertThat(RepositoryLocator.locate(repos, new HookRequest.Repo("/srv/fi/treasury/", null, "develop", null)))
                .containsExactly(byPath);
        assertThat(RepositoryLocator.locate(repos, new HookRequest.Repo("/home/dev/platform", null, "develop", null)))
                .containsExactly(byName);
        assertThat(RepositoryLocator.locate(repos, new HookRequest.Repo("/home/dev/unknown", null, "main", null))).isEmpty();
    }

    @Test
    void aWindowsCloneIsFoundByItsFolderName() {
        var ledger = repo(1, 1, "ledger", "/repos/ledger", "/app/data/git/1");
        assertThat(RepositoryLocator.locate(List.of(ledger), new HookRequest.Repo("E:\\own\\ledger", null, "main", null)))
                .containsExactly(ledger);
        assertThat(RepositoryLocator.folderName("E:/own/ledger/")).isEqualTo("ledger");
    }

    @Test
    void sameDirectoryNameInTwoProjectsIsNotGuessed() {
        var a = repo(1, 1, "ledger", "/srv/a/ledger", "/srv/a/ledger");
        var b = repo(2, 2, "ledger", "/srv/b/ledger", "/srv/b/ledger");
        assertThat(RepositoryLocator.locate(List.of(a, b), new HookRequest.Repo("/home/dev/ledger", null, "main", null))).hasSize(2);
    }

    @Test
    void pathsOutsideTheRepositoryAreDropped() {
        assertThat(HarnessService.cleanPath("cashflow/src/A.java")).isEqualTo("cashflow/src/A.java");
        assertThat(HarnessService.cleanPath("./cashflow/src/A.java")).isEqualTo("cashflow/src/A.java");
        assertThat(HarnessService.cleanPath("/etc/passwd")).isNull();
        assertThat(HarnessService.cleanPath("C:\\Users\\x\\a.txt")).isNull();
        assertThat(HarnessService.cleanPath("cashflow/../../secret")).isNull();
        assertThat(HarnessService.cleanPath(" ")).isNull();
    }
}
