package io.featureintel.shared;

import java.nio.file.Path;
import java.util.Locale;

/** Compares git remotes and local paths that point at the same repository. */
public final class GitUrls {

    private GitUrls() {
    }

    /** Normalizes git remotes so https, ssh and scp-style URLs of the same repository compare equal. */
    public static String normalizeRemote(String url) {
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

    public static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            return Path.of(path).toAbsolutePath().normalize().toString().replaceFirst("\\.git$", "").replaceAll("/+$", "");
        } catch (RuntimeException e) {
            return path;
        }
    }

}
