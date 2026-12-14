package io.featureintel.git;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.LogCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Read-only queries against a registered repository's local clone, at its reference branch (the branch the last scan
 * read the tree from). Used for questions the database does not answer: which files exist, and who touched a path.
 * File listings are cached per repository and head commit, so repeated lookups do not walk the tree again.
 */
@Component
public class GitReader {

    /** A commit that touched a path, newest first in {@link #history}. */
    public record PathCommit(String sha, String authorName, String authorEmail, Instant committedAt, String title,
                             boolean root, List<String> files) {
    }

    private record Listing(String head, List<String> files) {
    }

    private final Map<Long, Listing> listings = new ConcurrentHashMap<>();

    /** All file paths at the repository's reference branch, or an empty list when the clone is missing. */
    public List<String> files(CodeRepository repository) {
        return withRepository(repository, List.of(), (repo, head) -> {
            Listing cached = listings.get(repository.id());
            if (cached != null && cached.head().equals(head.getName())) {
                return cached.files();
            }
            List<String> files = new ArrayList<>();
            try (RevWalk walk = new RevWalk(repo); TreeWalk tw = new TreeWalk(repo)) {
                tw.addTree(walk.parseCommit(head).getTree());
                tw.setRecursive(true);
                while (tw.next()) {
                    files.add(tw.getPathString());
                }
            }
            List<String> result = List.copyOf(files);
            listings.put(repository.id(), new Listing(head.getName(), result));
            return result;
        });
    }

    /**
     * Commits on the reference branch that touched {@code path} (a file or a directory; empty for the whole
     * repository), newest first. Merge commits are skipped, so each entry is someone's actual change. With
     * {@code withFiles}, each entry also lists every file that commit changed (not only those under {@code path}).
     */
    public List<PathCommit> history(CodeRepository repository, String path, int limit, boolean withFiles) {
        return withRepository(repository, List.of(), (repo, head) -> {
            List<PathCommit> result = new ArrayList<>();
            try (Git git = new Git(repo);
                 RevWalk walk = new RevWalk(repo);
                 DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                df.setRepository(repo);
                df.setDetectRenames(false);
                LogCommand log = git.log().add(head).setRevFilter(org.eclipse.jgit.revwalk.filter.RevFilter.NO_MERGES);
                if (path != null && !path.isBlank()) {
                    log.addPath(trimSlashes(path));
                }
                for (RevCommit c : log.call()) {
                    List<String> files = withFiles ? changedFiles(df, walk, c) : List.of();
                    result.add(new PathCommit(c.getName(), c.getAuthorIdent().getName(),
                            c.getAuthorIdent().getEmailAddress().toLowerCase(Locale.ROOT),
                            c.getAuthorIdent().getWhenAsInstant(), c.getShortMessage(),
                            walk.parseCommit(c.getId()).getParentCount() == 0, files));
                    if (result.size() >= limit) {
                        break;
                    }
                }
            } catch (GitAPIException e) {
                throw new IllegalStateException("git log failed for " + repository.name() + ": " + e.getMessage(), e);
            }
            return result;
        });
    }

    /**
     * A path-filtered log rewrites parents to the previous commit that touched the path, so the diff is taken against
     * the commit's real first parent, read again from a separate walk.
     */
    private static List<String> changedFiles(DiffFormatter df, RevWalk walk, RevCommit logged) throws IOException {
        RevCommit c = walk.parseCommit(logged.getId());
        List<DiffEntry> entries = c.getParentCount() == 0
                ? df.scan((ObjectId) null, c.getTree())
                : df.scan(walk.parseCommit(c.getParent(0)).getTree(), c.getTree());
        List<String> files = new ArrayList<>();
        for (DiffEntry e : entries) {
            files.add(e.getChangeType() == DiffEntry.ChangeType.DELETE ? e.getOldPath() : e.getNewPath());
        }
        return files;
    }

    private interface RepoQuery<T> {
        T run(Repository repo, ObjectId head) throws IOException;
    }

    private static <T> T withRepository(CodeRepository repository, T missing, RepoQuery<T> query) {
        if (repository.localPath() == null || repository.referenceBranch() == null) {
            return missing;
        }
        Path dir = Path.of(repository.localPath());
        if (!GitScanner.isGitRepository(dir)) {
            return missing;
        }
        try (Repository repo = new FileRepositoryBuilder().setMustExist(true)
                .setGitDir(Files.isDirectory(dir.resolve(".git")) ? dir.resolve(".git").toFile() : dir.toFile())
                .build()) {
            ObjectId head = repo.resolve("refs/heads/" + repository.referenceBranch());
            if (head == null) {
                head = repo.resolve("refs/remotes/origin/" + repository.referenceBranch());
            }
            return head == null ? missing : query.run(repo, head);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + repository.name(), e);
        }
    }

    private static String trimSlashes(String path) {
        String p = path;
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }
}
