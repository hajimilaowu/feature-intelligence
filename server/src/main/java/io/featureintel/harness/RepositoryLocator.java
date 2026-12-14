package io.featureintel.harness;

import io.featureintel.git.CodeRepository;

import java.nio.file.Path;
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

    /** Normalizes git remotes so https, ssh and scp-style URLs of the same repository compare equal. */
    static String normalizeRemote(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String u = url.trim();
        if (u.startsWith("file://")) {
            u = u.substring("file://".length());
            return normalizePath(u);
        }
        if (!u.contains("://") && !u.matches("^[^/]+@[^/:]+:.*")) {
            return normalizePath(u); // plain local path used as a remote
        }
        u = u.replaceFirst("^[a-zA-Z+]+://", "");
        u = u.replaceFirst("^[^@/]+@", "");
        u = u.replaceFirst("^([^/:]+):(?!\\d+/)", "$1/"); // scp-style git@host:owner/repo
        u = u.replaceFirst("^([^/:]+):\\d+/", "$1/"); // drop explicit port
        u = u.replaceAll("/+$", "").replaceFirst("\\.git$", "");
        return u.toLowerCase(Locale.ROOT);
    }

    static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            return Path.of(path).toAbsolutePath().normalize().toString().replaceFirst("\\.git$", "").replaceAll("/+$", "");
        } catch (RuntimeException e) {
            return path;
        }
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
        String name = repo.root() == null ? null : Path.of(repo.root()).getFileName().toString();
        List<CodeRepository> byName = repositories.stream().filter(r -> Objects.equals(r.name(), name)).toList();
        return byName; // several matches are reported as ambiguous unless the hook config names the project
    }
}
