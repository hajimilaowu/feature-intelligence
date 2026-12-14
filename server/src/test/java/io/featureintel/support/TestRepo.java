package io.featureintel.support;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.lib.PersonIdent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;

/** Tiny fluent helper to build git histories in tests. */
public final class TestRepo implements AutoCloseable {

    private final Git git;
    private final Path dir;
    private Instant clock = Instant.parse("2026-11-01T00:00:00Z");

    private TestRepo(Git git, Path dir) {
        this.git = git;
        this.dir = dir;
    }

    public static TestRepo init(Path dir) throws Exception {
        Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call();
        var config = git.getRepository().getConfig();
        config.setBoolean("commit", null, "gpgsign", false);
        config.setString("user", null, "name", "Lead");
        config.setString("user", null, "email", "lead@test.local");
        config.save();
        return new TestRepo(git, dir);
    }

    public static TestRepo open(Path dir) throws Exception {
        TestRepo repo = new TestRepo(Git.open(dir.toFile()), dir);
        repo.clock = Instant.parse("2026-12-01T00:00:00Z");
        return repo;
    }

    public Path dir() {
        return dir;
    }

    /** Sets the clock used for the next commits (each commit advances it by one hour). */
    public TestRepo at(Instant instant) {
        this.clock = instant;
        return this;
    }

    public TestRepo checkout(String branch, boolean create) throws Exception {
        git.checkout().setName(branch).setCreateBranch(create).call();
        return this;
    }

    public TestRepo commit(String author, String file, String line, String message) throws Exception {
        Path f = dir.resolve(file);
        Files.createDirectories(f.getParent());
        Files.writeString(f, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        git.add().addFilepattern(".").call();
        clock = clock.plusSeconds(3600);
        PersonIdent who = new PersonIdent(author, author + "@test.local", clock, ZoneOffset.UTC);
        git.commit().setAuthor(who).setCommitter(who).setMessage(message).setSign(false).call();
        return this;
    }

    public TestRepo merge(String branch, String into) throws Exception {
        checkout(into, false);
        git.merge().include(git.getRepository().resolve(branch)).setFastForward(MergeCommand.FastForwardMode.NO_FF)
                .setMessage("Merge " + branch).call();
        return this;
    }

    public TestRepo deleteBranch(String branch) throws Exception {
        git.branchDelete().setBranchNames(branch).setForce(true).call();
        return this;
    }

    /** The commit a branch points at. */
    public String head(String branch) throws Exception {
        return git.getRepository().resolve(branch).getName();
    }

    /** Reverts a commit on the current branch with git's standard "This reverts commit" message. */
    public TestRepo revert(String author, String sha) throws Exception {
        var reverted = git.revert().include(git.getRepository().resolve(sha)).call();
        clock = clock.plusSeconds(3600);
        PersonIdent who = new PersonIdent(author, author + "@test.local", clock, ZoneOffset.UTC);
        git.commit().setAmend(true).setAuthor(who).setCommitter(who).setMessage(reverted.getFullMessage()).setSign(false).call();
        return this;
    }

    /** Applies a commit from another branch onto the current branch. */
    public TestRepo cherryPick(String sha) throws Exception {
        git.cherryPick().include(git.getRepository().resolve(sha)).call();
        return this;
    }

    @Override
    public void close() {
        git.close();
    }
}
