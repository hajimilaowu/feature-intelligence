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

    private record EndpointIndex(String head, List<EndpointExtractor.Endpoint> endpoints) {
    }

    /** Larger source files are not read for endpoints; controllers are rarely that big. */
    private static final long MAX_SOURCE_BYTES = 512 * 1024;
    /** How far back {@link #commitsMentioning} looks on the reference branch. */
    static final int MENTION_SCAN_LIMIT = 5000;

    private final Map<Long, Listing> listings = new ConcurrentHashMap<>();
    private final Map<Long, EndpointIndex> endpointIndexes = new ConcurrentHashMap<>();

    /**
     * HTTP endpoints declared in the repository's main source code at the reference branch, cached per head commit.
     */
    public List<EndpointExtractor.Endpoint> endpoints(CodeRepository repository) {
        return withRepository(repository, List.of(), (repo, head) -> {
            EndpointIndex cached = endpointIndexes.get(repository.id());
            if (cached != null && cached.head().equals(head.getName())) {
                return cached.endpoints();
            }
            List<EndpointExtractor.Endpoint> found = new ArrayList<>();
            try (RevWalk walk = new RevWalk(repo); TreeWalk tw = new TreeWalk(repo)) {
                tw.addTree(walk.parseCommit(head).getTree());
                tw.setRecursive(true);
                while (tw.next()) {
                    String path = tw.getPathString();
                    if (!EndpointExtractor.isCandidate(path)) {
                        continue;
                    }
                    var loader = repo.open(tw.getObjectId(0));
                    if (loader.getSize() > MAX_SOURCE_BYTES) {
                        continue;
                    }
                    String source = new String(loader.getBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    found.addAll(EndpointExtractor.extract(path, source));
                }
            }
            List<EndpointExtractor.Endpoint> result = List.copyOf(found);
            endpointIndexes.put(repository.id(), new EndpointIndex(head.getName(), result));
            return result;
        });
    }

    /**
     * Commits on the reference branch whose message mentions {@code text} (case-insensitive, for ticket ids such as
     * PAY-321), newest first, with the files each changed.
     */
    public List<PathCommit> commitsMentioning(CodeRepository repository, String text, int limit) {
        String needle = text.toLowerCase(Locale.ROOT);
        return withRepository(repository, List.of(), (repo, head) -> {
            List<PathCommit> result = new ArrayList<>();
            try (Git git = new Git(repo);
                 RevWalk walk = new RevWalk(repo);
                 DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                df.setRepository(repo);
                df.setDetectRenames(false);
                int seen = 0;
                for (RevCommit c : git.log().add(head).call()) {
                    if (++seen > MENTION_SCAN_LIMIT || result.size() >= limit) {
                        break;
                    }
                    if (!mentions(c.getFullMessage(), needle)) {
                        continue;
                    }
                    RevCommit parsed = walk.parseCommit(c.getId());
                    result.add(new PathCommit(c.getName(), c.getAuthorIdent().getName(),
                            c.getAuthorIdent().getEmailAddress().toLowerCase(Locale.ROOT),
                            c.getAuthorIdent().getWhenAsInstant(), c.getShortMessage(), parsed.getParentCount() == 0,
                            changedFiles(df, walk, c)));
                }
            } catch (GitAPIException e) {
                throw new IllegalStateException("git log failed for " + repository.name() + ": " + e.getMessage(), e);
            }
            return result;
        });
    }

    private record TextSearches(String head, Map<String, List<String>> byNeedle) {
    }

    private static final Set<String> TEXT_EXTENSIONS = Set.of("java", "kt", "scala", "groovy", "ts", "tsx", "js", "jsx",
            "vue", "svelte", "html", "htm", "json", "yml", "yaml", "properties", "xml", "md", "sql", "py", "go", "cs", "rb",
            "php", "swift", "dart", "txt", "ftl", "jsp");
    private static final int MAX_CACHED_SEARCHES = 200;
    private final Map<Long, TextSearches> textSearches = new ConcurrentHashMap<>();

    /**
     * Files at the reference branch whose text contains {@code needle} (case-insensitive): page titles, menu entries,
     * messages and comments carry the business names people use ("岗位管理"). Source and resource files only, tests
     * left out, at most {@code limit} paths. Cached per head commit.
     */
    public List<String> filesContaining(CodeRepository repository, String needle, int limit) {
        String lowerNeedle = needle.toLowerCase(Locale.ROOT);
        return withRepository(repository, List.of(), (repo, head) -> {
            TextSearches cache = textSearches.compute(repository.id(), (id, old) ->
                    old != null && old.head().equals(head.getName()) ? old : new TextSearches(head.getName(), new ConcurrentHashMap<>()));
            List<String> cached = cache.byNeedle().get(lowerNeedle);
            if (cached != null) {
                return cached.stream().limit(limit).toList();
            }
            byte[] needleBytes = lowerNeedle.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            List<String> found = new ArrayList<>();
            try (RevWalk walk = new RevWalk(repo); TreeWalk tw = new TreeWalk(repo)) {
                tw.addTree(walk.parseCommit(head).getTree());
                tw.setRecursive(true);
                while (tw.next() && found.size() < 100) {
                    String path = tw.getPathString();
                    String lowerPath = path.toLowerCase(Locale.ROOT);
                    int dot = lowerPath.lastIndexOf('.');
                    if (dot < 0 || !TEXT_EXTENSIONS.contains(lowerPath.substring(dot + 1)) || lowerPath.contains("/test/")
                            || lowerPath.contains("node_modules/") || lowerPath.contains("/dist/")) {
                        continue;
                    }
                    var loader = repo.open(tw.getObjectId(0));
                    if (loader.getSize() > MAX_SOURCE_BYTES) {
                        continue;
                    }
                    byte[] bytes = loader.getBytes();
                    if (containsIgnoreCase(bytes, needleBytes, lowerNeedle)) {
                        found.add(path);
                    }
                }
            }
            if (cache.byNeedle().size() >= MAX_CACHED_SEARCHES) {
                cache.byNeedle().clear();
            }
            List<String> result = List.copyOf(found);
            cache.byNeedle().put(lowerNeedle, result);
            return result.stream().limit(limit).toList();
        });
    }

    /** Raw byte search first (cheap, exact for CJK); a decoded case-insensitive check only for ASCII needles. */
    private static boolean containsIgnoreCase(byte[] haystack, byte[] needle, String lowerNeedle) {
        if (indexOf(haystack, needle) >= 0) {
            return true;
        }
        boolean ascii = lowerNeedle.chars().allMatch(c -> c < 128);
        return ascii && new String(haystack, java.nio.charset.StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** "PAY-32" must not match inside "PAY-321". */
    private static boolean mentions(String message, String needle) {
        String lower = message.toLowerCase(Locale.ROOT);
        int at = lower.indexOf(needle);
        while (at >= 0) {
            int end = at + needle.length();
            boolean before = at == 0 || !Character.isLetterOrDigit(lower.charAt(at - 1));
            boolean after = end >= lower.length() || !Character.isLetterOrDigit(lower.charAt(end));
            if (before && after) {
                return true;
            }
            at = lower.indexOf(needle, at + 1);
        }
        return false;
    }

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

    /**
     * For each commit, the first of the given branches whose head contains it. Commits the clone does not have, and
     * branches it cannot resolve, are skipped.
     *
     * @param branchHeads branch name to head sha, in the order to try
     */
    public Map<String, String> containingBranch(CodeRepository repository, Collection<String> shas,
                                                Map<String, String> branchHeads) {
        if (shas.isEmpty() || branchHeads.isEmpty()) {
            return Map.of();
        }
        return withRepository(repository, Map.of(), (repo, ignored) -> {
            Map<String, String> result = new LinkedHashMap<>();
            try (RevWalk walk = new RevWalk(repo)) {
                Map<String, RevCommit> heads = new LinkedHashMap<>();
                for (var e : branchHeads.entrySet()) {
                    try {
                        heads.put(e.getKey(), walk.parseCommit(ObjectId.fromString(e.getValue())));
                    } catch (IOException | IllegalArgumentException missing) {
                        // A head the clone does not have cannot contain anything we can check.
                    }
                }
                for (String sha : shas) {
                    RevCommit commit;
                    try {
                        commit = walk.parseCommit(ObjectId.fromString(sha));
                    } catch (IOException | IllegalArgumentException missing) {
                        continue;
                    }
                    for (var h : heads.entrySet()) {
                        if (walk.isMergedInto(commit, h.getValue())) {
                            result.put(sha, h.getKey());
                            break;
                        }
                    }
                }
            }
            return result;
        });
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
