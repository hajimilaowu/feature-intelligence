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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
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
    public record Snapshot(String referenceBranch, List<ScannedBranch> branches, List<ScannedCommit> newCommits,
                           List<String> files, String rootPom, String codeownersFile, String codeownersContent,
                           Map<String, List<String>> exclusiveCommitsByBranch) {
    }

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
                         java.util.function.Predicate<String> isShared) {
        try (Repository repo = new FileRepositoryBuilder().setMustExist(true)
                .setGitDir(Files.isDirectory(repoDir.resolve(".git")) ? repoDir.resolve(".git").toFile() : repoDir.toFile())
                .build();
             RevWalk walk = new RevWalk(repo)) {

            Map<String, ObjectId> heads = branchHeads(repo);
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

    /** Local branches, plus remote-tracking branches of origin that have no local counterpart. */
    private static Map<String, ObjectId> branchHeads(Repository repo) throws IOException {
        Map<String, ObjectId> heads = new TreeMap<>();
        for (Ref ref : repo.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
            heads.put(ref.getName().substring(Constants.R_HEADS.length()), ref.getObjectId());
        }
        String remotePrefix = Constants.R_REMOTES + "origin/";
        for (Ref ref : repo.getRefDatabase().getRefsByPrefix(remotePrefix)) {
            String name = ref.getName().substring(remotePrefix.length());
            if (!name.equals("HEAD")) {
                heads.putIfAbsent(name, ref.getObjectId());
            }
        }
        return heads;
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

    static List<String> reviewers(String message) {
        List<String> emails = new ArrayList<>();
        Matcher m = REVIEWED_BY.matcher(message == null ? "" : message);
        while (m.find()) {
            emails.add(m.group(2).trim().toLowerCase(Locale.ROOT));
        }
        return emails;
    }

    private static Map<String, List<String>> exclusiveCommits(Repository repo, Map<String, ObjectId> heads,
                                                              java.util.function.Predicate<String> isShared) throws IOException {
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
