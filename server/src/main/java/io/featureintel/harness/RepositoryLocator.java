package io.featureintel.harness;

import io.featureintel.git.CodeRepository;
import io.featureintel.shared.GitUrls;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Matches a developer's local clone to a registered repository. A clone lives at a different path than the server's
 * copy, so the remote URL is the primary key; same-machine paths and the directory name are fallbacks.
 */
final class RepositoryLocator {

    private RepositoryLocator() {
    }

    static String normalizeRemote(String url) {
        return GitUrls.normalizeRemote(url);
    }

    static String normalizePath(String path) {
        return GitUrls.normalizePath(path);
    }

    /** Last folder of a clone's path, from Windows clients too ("E:\\own\\ledger" is "ledger" on a Linux server). */
    static String folderName(String root) {
        if (root == null || root.isBlank()) {
            return null;
        }
        String[] parts = root.strip().split("[/\\\\]+");
        return parts.length == 0 ? null : parts[parts.length - 1];
    }

    static List<CodeRepository> locate(List<CodeRepository> repositories, HookRequest.Repo repo) {
        if (repo == null) {
            return List.of();
        }
        String remote = normalizeRemote(repo.remoteUrl());
        if (remote != null) {
            List<CodeRepository> byRemote = repositories.stream()
                    .filter(r -> remote.equals(normalizeRemote(r.location())))
                    .toList();
            if (!byRemote.isEmpty()) {
                return byRemote;
            }
        }
        String root = normalizePath(repo.root());
        if (root != null) {
            List<CodeRepository> byPath = repositories.stream()
                    .filter(r -> root.equals(normalizePath(r.localPath())) || root.equals(normalizePath(r.location())))
                    .toList();
            if (!byPath.isEmpty()) {
                return byPath;
            }
        }
        String name = folderName(repo.root());
        List<CodeRepository> byName = repositories.stream().filter(r -> Objects.equals(r.name(), name)).toList();
        return byName; // several matches are reported as ambiguous unless the hook config names the project
    }
}
