package io.featureintel.git;

import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/** Registers repositories. Scanning is done by {@link ScanService}. */
@Service
public class RepositoryService {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,200}");

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final GitProperties properties;
    private final GitQueries queries;

    RepositoryService(JdbcClient jdbc, ProjectService projects, GitProperties properties, GitQueries queries) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.properties = properties;
        this.queries = queries;
    }

    /**
     * @param location a local filesystem path to a git repository, or a clone URL (https://, ssh://, git@, file://)
     */
    @Transactional
    public CodeRepository register(String projectKey, String name, String location, List<String> integrationBranches) {
        Project project = projects.getByKey(projectKey);
        if (name == null || !NAME.matcher(name).matches()) {
            throw new BadRequestException("Repository name must match " + NAME.pattern());
        }
        String localPath;
        if (isRemote(location)) {
            localPath = properties.workspace().resolve("repos").resolve(project.key()).resolve(name).toAbsolutePath().toString();
        } else {
            Path path = Path.of(location).toAbsolutePath().normalize();
            if (!Files.isDirectory(path) || !GitScanner.isGitRepository(path)) {
                throw new BadRequestException("Not a git repository: " + location);
            }
            localPath = path.toString();
        }
        List<String> integration = integrationBranches == null || integrationBranches.isEmpty()
                ? List.of("develop") : integrationBranches.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        long id = jdbc.sql("""
                        insert into code_repository(project_id, name, location, local_path, integration_branches)
                        values (?, ?, ?, ?, ?) returning id""")
                .params(project.id(), name, location, localPath, String.join(",", integration))
                .query(Long.class).single();
        return queries.repository(id);
    }

    @Transactional
    public CodeRepository updateIntegrationBranches(long repositoryId, List<String> integrationBranches) {
        if (integrationBranches == null || integrationBranches.isEmpty()) {
            throw new BadRequestException("At least one integration branch is required");
        }
        jdbc.sql("update code_repository set integration_branches = ?, updated_at = now() where id = ?")
                .params(String.join(",", integrationBranches), repositoryId).update();
        return queries.repository(repositoryId);
    }

    static boolean isRemote(String location) {
        return location.startsWith("https://") || location.startsWith("http://") || location.startsWith("ssh://")
                || location.startsWith("git@") || location.startsWith("file://");
    }
}
