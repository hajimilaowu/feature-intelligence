package io.featureintel.git;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a git repository with JGit. Read-only: never writes to the scanned repository
 * (apart from clone / fetch into the workspace for remote repositories).
 */
public class GitScanner {

    public record ScannedBranch(String name, String headSha, Instant lastCommitAt) {
    }

    public record FileChange(String path, int linesAdded, int linesDeleted) {
    }

    public record ScannedCommit(String sha, String authorName, String authorEmail, Instant committedAt,
                                String message, int parentCount, List<FileChange> files,
                                List<String> reviewerEmails) {
        public int linesAdded() {
            return files.stream().mapToInt(FileChange::linesAdded).sum();
        }

        public int linesDeleted() {
            return files.stream().mapToInt(FileChange::linesDeleted).sum();
        }
    }

    /**
     * @param referenceBranch          branch used to read the tree (modules, CODEOWNERS)
     * @param files                    all file paths at the reference branch
     * @param exclusiveCommitsByBranch for each non-shared branch: commits not reachable from any shared branch
     */
    /** A commit that landed on an integration branch, with the change it brought relative to its first parent. */
    public record IntegrationCommit(String sha, List<String> parents, String authorName, String authorEmail,
                                    Instant committedAt, String message, List<FileChange> files, String fingerprint) {
    }

    public record Snapshot(String referenceBranch, List<ScannedBranch> branches, List<ScannedCommit> newCommits,
                           List<String> files, String rootPom, String codeownersFile, String codeownersContent,
                           Map<String, List<String>> exclusiveCommitsByBranch) {
    }

    private static final String ORIGIN = Constants.R_REMOTES + "origin/";
    private static final Pattern REVIEWED_BY = Pattern.compile("(?im)^Reviewed-by:\\s*(.*?)\\s*<([^>]+)>\\s*$");

    /** Clones a remote repository into {@code target}, or fetches it when already cloned. */
    public static void cloneOrFetch(String uri, Path target) {
        try {
            if (Files.isDirectory(target.resolve(".git")) || Files.exists(target.resolve("HEAD"))) {
                try (Git git = Git.open(target.toFile())) {
                    git.fetch().setRemoveDeletedRefs(true).call();
                }
            } else {
                Files.createDirectories(target.getParent());
                Git.cloneRepository().setURI(uri).setDirectory(target.toFile())
                        .setCloneAllBranches(true).setNoCheckout(true).call().close();
            }
        } catch (GitAPIException e) {
            throw new IllegalStateException("Git clone/fetch failed for " + uri + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static boolean isGitRepository(Path path) {
        return Files.isDirectory(path.resolve(".git")) || (Files.exists(path.resolve("HEAD")) && Files.isDirectory(path.resolve("objects")));
    }

    /**
     * @param preferredReference branch names to read the tree from, in order (integration first, then main)
     * @param isShared           whether a branch name is shared (main / integration / release)
     */
    public Snapshot scan(Path repoDir, Set<String> knownShas, List<String> preferredReference,
                         Predicate<String> isShared) {
        try (Repository repo = new FileRepositoryBuilder().setMustExist(true)
                .setGitDir(Files.isDirectory(repoDir.resolve(".git")) ? repoDir.resolve(".git").toFile() : repoDir.toFile())
                .build();
             RevWalk walk = new RevWalk(repo)) {

            Map<String, ObjectId> heads = branchHeads(repo, isShared);
            List<ScannedBranch> branches = new ArrayList<>();
            for (var e : heads.entrySet()) {
                RevCommit c = walk.parseCommit(e.getValue());
                branches.add(new ScannedBranch(e.getKey(), c.getName(), c.getAuthorIdent().getWhenAsInstant()));
            }
            branches.sort(Comparator.comparing(ScannedBranch::name));

            List<ScannedCommit> newCommits = readNewCommits(repo, heads.values(), knownShas);

            String reference = preferredReference.stream().filter(heads::containsKey).findFirst()
                    .orElseGet(() -> heads.isEmpty() ? null : heads.keySet().iterator().next());
            List<String> files = new ArrayList<>();
            String rootPom = null;
            String codeownersFile = null;
            String codeownersContent = null;
            if (reference != null) {
                RevCommit refCommit = walk.parseCommit(heads.get(reference));
                Map<String, ObjectId> blobs = new HashMap<>();
                try (TreeWalk tw = new TreeWalk(repo)) {
                    tw.addTree(refCommit.getTree());
                    tw.setRecursive(true);
                    while (tw.next()) {
                        files.add(tw.getPathString());
                        blobs.put(tw.getPathString(), tw.getObjectId(0));
                    }
                }
                if (blobs.containsKey("pom.xml")) {
                    rootPom = read(repo, blobs.get("pom.xml"));
                }
                for (String loc : CodeownersParser.LOCATIONS) {
                    if (blobs.containsKey(loc)) {
                        codeownersFile = loc;
                        codeownersContent = read(repo, blobs.get(loc));
                        break;
                    }
                }
            }

            Map<String, List<String>> exclusive = exclusiveCommits(repo, heads, isShared);
            return new Snapshot(reference, branches, newCommits, files, rootPom, codeownersFile, codeownersContent, exclusive);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to scan " + repoDir, e);
        }
    }

    /**
     * Every branch once, whether it exists locally, on origin or both. People rarely pull their local develop or main,
     * so when origin is ahead its head is used: that is where colleagues' merges arrive.
     */
    private static Map<String, ObjectId> branchHeads(Repository repo, Predicate<String> isShared) throws IOException {
        Set<String> names = new TreeSet<>();
        for (String prefix : List.of(Constants.R_HEADS, ORIGIN, LocalFetcher.FETCHED_REFS)) {
            for (Ref ref : repo.getRefDatabase().getRefsByPrefix(prefix)) {
                String name = ref.getName().substring(prefix.length());
                if (prefix.equals(Constants.R_HEADS) || !name.equals("HEAD")) {
                    names.add(name);
                }
            }
        }
        Map<String, ObjectId> heads = new TreeMap<>();
        for (String name : names) {
            ObjectId head = branchHead(repo, name, isShared.test(name));
            if (head != null) {
                heads.put(name, head);
            }
        }
        return heads;
    }

    /**
     * The commit a branch is at. The newer of the local branch and origin's wins. When both have commits the other lacks,
     * a shared branch follows origin (what the team sees) and a personal branch follows the local clone.
     */
    static ObjectId branchHead(Repository repo, String name, boolean shared) throws IOException {
        ObjectId tracking = objectId(repo, ORIGIN + name);
        ObjectId fetched = objectId(repo, LocalFetcher.FETCHED_REFS + name);
        ObjectId origin = newer(repo, fetched, tracking);
        ObjectId local = objectId(repo, Constants.R_HEADS + name);
        return shared ? newer(repo, origin, local) : newer(repo, local, origin);
    }

    /** The descendant of the two, or {@code preferred} when neither contains the other. */
    private static ObjectId newer(Repository repo, ObjectId preferred, ObjectId other) throws IOException {
        if (preferred == null || other == null) {
            return preferred == null ? other : preferred;
        }
        if (preferred.equals(other)) {
            return preferred;
        }
        try (RevWalk walk = new RevWalk(repo)) {
            return walk.isMergedInto(walk.parseCommit(preferred), walk.parseCommit(other)) ? other : preferred;
        }
    }

    private static ObjectId objectId(Repository repo, String refName) throws IOException {
        Ref ref = repo.exactRef(refName);
        return ref == null ? null : ref.getObjectId();
    }

    private static List<ScannedCommit> readNewCommits(Repository repo, Collection<ObjectId> heads, Set<String> knownShas) throws IOException {
        List<ScannedCommit> result = new ArrayList<>();
        try (RevWalk walk = new RevWalk(repo);
             DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE);
             ObjectReader reader = repo.newObjectReader()) {
            df.setRepository(repo);
            df.setDiffComparator(RawTextComparator.DEFAULT);
            df.setDetectRenames(false);
            for (ObjectId head : heads) {
                walk.markStart(walk.parseCommit(head));
            }
            for (RevCommit c : walk) {
                if (knownShas.contains(c.getName())) {
                    continue;
                }
                List<FileChange> files = c.getParentCount() > 1 ? List.of() : fileChanges(df, reader, walk, c);
                String message = c.getFullMessage();
                result.add(new ScannedCommit(c.getName(), c.getAuthorIdent().getName(),
                        c.getAuthorIdent().getEmailAddress(), c.getAuthorIdent().getWhenAsInstant(),
                        message, c.getParentCount(), files, reviewers(message)));
            }
        }
        // Oldest first, so the database insertion order follows history.
        Collections.reverse(result);
        return result;
    }

    private static List<FileChange> fileChanges(DiffFormatter df, ObjectReader reader, RevWalk walk, RevCommit c) throws IOException {
        List<DiffEntry> entries;
        if (c.getParentCount() == 0) {
            entries = df.scan(new EmptyTreeIterator(), new CanonicalTreeParser(null, reader, c.getTree()));
        } else {
            RevCommit parent = walk.parseCommit(c.getParent(0));
            entries = df.scan(parent.getTree(), c.getTree());
        }
        List<FileChange> files = new ArrayList<>(entries.size());
        for (DiffEntry entry : entries) {
            int added = 0;
            int deleted = 0;
            for (Edit edit : df.toFileHeader(entry).toEditList()) {
                added += edit.getLengthB();
                deleted += edit.getLengthA();
            }
            String path = entry.getChangeType() == DiffEntry.ChangeType.DELETE ? entry.getOldPath() : entry.getNewPath();
            files.add(new FileChange(path, added, deleted));
        }
        return files;
    }

    /**
     * The first-parent commits that moved {@code branch} from {@code oldSha} to {@code newSha}, oldest first.
     * A merge commit counts as one change (its diff against the first parent), so a merged pull request with ten
     * commits is one change, as is a squash merge or a direct commit.
     */
    public List<IntegrationCommit> integrationCommits(Path repoDir, String oldSha, String newSha, int limit) {
        try (Repository repo = open(repoDir);
             RevWalk walk = new RevWalk(repo);
             DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE);
             ObjectReader reader = repo.newObjectReader()) {
            df.setRepository(repo);
            df.setDiffComparator(RawTextComparator.DEFAULT);
            df.setDetectRenames(false);
            walk.setFirstParent(true);
            walk.markStart(walk.parseCommit(ObjectId.fromString(newSha)));
            RevCommit old;
            try {
                ObjectId id = repo.resolve(oldSha + "^{commit}");
                old = id == null ? null : walk.parseCommit(id);
            } catch (org.eclipse.jgit.errors.MissingObjectException | org.eclipse.jgit.errors.IncorrectObjectTypeException e) {
                old = null;
            }
            if (old == null) {
                return List.of(); // the previous head is gone (history rewritten and collected): start a new baseline
            }
            walk.markUninteresting(old);
            List<IntegrationCommit> result = new ArrayList<>();
            for (RevCommit c : walk) {
                if (result.size() >= limit) {
                    break;
                }
                List<String> parents = Arrays.stream(c.getParents()).map(RevCommit::getName).toList();
                result.add(new IntegrationCommit(c.getName(), parents, c.getAuthorIdent().getName(),
                        c.getAuthorIdent().getEmailAddress(), c.getAuthorIdent().getWhenAsInstant(), c.getFullMessage(),
                        fileChanges(df, reader, walk, c), fingerprint(repo, walk, c)));
            }
            Collections.reverse(result);
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read integration commits of " + repoDir, e);
        }
    }

    /**
     * A hash of what a commit changes (paths and added / removed lines, without line numbers or blob ids), so the same
     * change merged twice, or cherry-picked onto another integration branch, is recognised.
     */
    private static String fingerprint(Repository repo, RevWalk walk, RevCommit c) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DiffFormatter patch = new DiffFormatter(out)) {
            patch.setRepository(repo);
            patch.setContext(0);
            patch.setDetectRenames(false);
            List<DiffEntry> entries = c.getParentCount() == 0
                    ? patch.scan(new EmptyTreeIterator(), new CanonicalTreeParser(null, repo.newObjectReader(), c.getTree()))
                    : patch.scan(walk.parseCommit(c.getParent(0)).getTree(), c.getTree());
            entries = new ArrayList<>(entries);
            entries.sort(Comparator.comparing(e -> e.getChangeType() == DiffEntry.ChangeType.DELETE ? e.getOldPath() : e.getNewPath()));
            patch.format(entries);
        }
        StringBuilder normalized = new StringBuilder();
        for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
            if (line.startsWith("+++ ") || line.startsWith("--- ") || line.startsWith("diff --git")) {
                normalized.append(line).append('\n');
            } else if ((line.startsWith("+") || line.startsWith("-")) && !line.startsWith("index ")) {
                normalized.append(line).append('\n');
            }
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Repository open(Path repoDir) throws IOException {
        return new FileRepositoryBuilder().setMustExist(true)
                .setGitDir(Files.isDirectory(repoDir.resolve(".git")) ? repoDir.resolve(".git").toFile() : repoDir.toFile())
                .build();
    }

    static List<String> reviewers(String message) {
        List<String> emails = new ArrayList<>();
        Matcher m = REVIEWED_BY.matcher(message == null ? "" : message);
        while (m.find()) {
            emails.add(m.group(2).trim().toLowerCase(Locale.ROOT));
        }
        return emails;
    }

    private static Map<String, List<String>> exclusiveCommits(Repository repo, Map<String, ObjectId> heads,
                                                              Predicate<String> isShared) throws IOException {
        Map<String, List<String>> result = new TreeMap<>();
        List<ObjectId> shared = heads.entrySet().stream().filter(e -> isShared.test(e.getKey())).map(Map.Entry::getValue).toList();
        for (var e : heads.entrySet()) {
            if (isShared.test(e.getKey())) {
                continue;
            }
            try (RevWalk walk = new RevWalk(repo)) {
                walk.markStart(walk.parseCommit(e.getValue()));
                for (ObjectId s : shared) {
                    walk.markUninteresting(walk.parseCommit(s));
                }
                List<String> shas = new ArrayList<>();
                for (RevCommit c : walk) {
                    shas.add(c.getName());
                }
                result.put(e.getKey(), shas);
            }
        }
        return result;
    }

    private static String read(Repository repo, ObjectId blob) throws IOException {
        return new String(repo.open(blob).getBytes(), StandardCharsets.UTF_8);
    }
}
