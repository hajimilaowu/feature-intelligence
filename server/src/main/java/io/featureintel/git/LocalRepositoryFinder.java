package io.featureintel.git;

import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds the Git repositories under a folder, so someone running Feature Intelligence on their own computer picks them
 * from a list instead of typing paths. Only exists in local mode: a shared server must not list its own disk.
 */
@Service
@ConditionalOnProperty(name = "fi.local", havingValue = "true")
class LocalRepositoryFinder {

    /** @param registeredIn key of the project it already belongs to, or null */
    record Found(String name, String path, List<String> integrationBranches, String registeredIn) {
    }

    private static final int MAX_DEPTH = 3;
    private static final int MAX_RESULTS = 200;
    private static final Set<String> SKIPPED = Set.of("node_modules", "target", "build", "dist", "vendor", "venv",
            "windows", "program files", "program files (x86)", "$recycle.bin", "system volume information");
    private static final List<String> INTEGRATION = List.of("develop", "dev");
    private static final List<String> MAIN = List.of("main", "master");

    private final GitQueries queries;
    private final ProjectService projects;

    LocalRepositoryFinder(GitQueries queries, ProjectService projects) {
        this.queries = queries;
        this.projects = projects;
    }

    List<Found> find(String folder) {
        Path root;
        try {
            // "copy as path" in Windows Explorer adds quotes
            root = Path.of(folder.strip().replaceAll("^\"|\"$", ""));
        } catch (InvalidPathException e) {
            throw new BadRequestException("这不是有效的文件夹路径：" + folder);
        }
        if (!root.isAbsolute()) {
            throw new BadRequestException("请填完整路径，例如 E:\\own");
        }
        root = root.normalize();
        if (!Files.isDirectory(root)) {
            throw new BadRequestException("找不到这个文件夹：" + folder.strip());
        }
        List<Path> repositories = new ArrayList<>();
        collect(root, 0, repositories);
        List<CodeRepository> registered = queries.allRepositories();
        return repositories.stream().map(path -> describe(path, registered)).toList();
    }

    private void collect(Path folder, int depth, List<Path> result) {
        if (result.size() >= MAX_RESULTS) {
            return;
        }
        if (Files.isDirectory(folder.resolve(".git"))) {
            result.add(folder);
            return;
        }
        if (depth == MAX_DEPTH) {
            return;
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(folder)) {
            children = stream.filter(LocalRepositoryFinder::worthOpening).sorted().toList();
        } catch (IOException | java.io.UncheckedIOException e) {
            return; // no permission to look inside: not one of the person's projects
        }
        children.forEach(child -> collect(child, depth + 1, result));
    }

    private static boolean worthOpening(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return !name.startsWith(".") && !SKIPPED.contains(name) && Files.isDirectory(path) && !Files.isSymbolicLink(path);
    }

    private Found describe(Path path, List<CodeRepository> registered) {
        String project = registered.stream().filter(r -> path.toString().equals(r.localPath())).findFirst()
                .map(r -> projects.getById(r.projectId()).key()).orElse(null);
        Path name = path.getFileName();
        return new Found(name == null ? path.toString() : name.toString(), path.toString(), integrationBranches(path), project);
    }

    /** Where this repository's work comes together: develop when there is one, otherwise main, otherwise what is checked out. */
    private static List<String> integrationBranches(Path path) {
        try (Repository repo = new FileRepositoryBuilder().setMustExist(true).setGitDir(path.resolve(".git").toFile()).build()) {
            for (String name : Stream.concat(INTEGRATION.stream(), MAIN.stream()).toList()) {
                if (GitScanner.branchHead(repo, name, true) != null) {
                    return List.of(name);
                }
            }
            String head = repo.getFullBranch();
            return head != null && head.startsWith(Constants.R_HEADS)
                    ? List.of(head.substring(Constants.R_HEADS.length())) : List.of("main");
        } catch (IOException e) {
            return List.of("main");
        }
    }
}
