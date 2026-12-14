package io.featureintel.git;

import io.featureintel.project.ProjectService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
class GitController {

    private final RepositoryService repositories;
    private final ScanService scans;
    private final GitQueries queries;
    private final ProjectService projects;

    GitController(RepositoryService repositories, ScanService scans, GitQueries queries, ProjectService projects) {
        this.repositories = repositories;
        this.scans = scans;
        this.queries = queries;
        this.projects = projects;
    }

    record RegisterRepository(@NotBlank String name, @NotBlank String location, List<String> integrationBranches) {
    }

    record UpdateIntegrationBranches(List<String> integrationBranches) {
    }

    @GetMapping("/projects/{key}/repositories")
    List<CodeRepository> list(@PathVariable String key) {
        return queries.repositories(projects.getByKey(key).id());
    }

    @PostMapping("/projects/{key}/repositories")
    @ResponseStatus(HttpStatus.CREATED)
    CodeRepository register(@PathVariable String key, @Valid @RequestBody RegisterRepository body) {
        return repositories.register(key, body.name(), body.location(), body.integrationBranches());
    }

    @PostMapping("/projects/{key}/scan")
    List<ScanReport> scanProject(@PathVariable String key) {
        return scans.scanProject(key);
    }

    @GetMapping("/repositories/{id}")
    CodeRepository get(@PathVariable long id) {
        return queries.repository(id);
    }

    @PutMapping("/repositories/{id}/integration-branches")
    CodeRepository updateIntegrationBranches(@PathVariable long id, @RequestBody UpdateIntegrationBranches body) {
        return repositories.updateIntegrationBranches(id, body.integrationBranches());
    }

    @PostMapping("/repositories/{id}/scan")
    ScanReport scan(@PathVariable long id) {
        return scans.scan(id);
    }

    @GetMapping("/repositories/{id}/branches")
    List<Branch> branches(@PathVariable long id) {
        return queries.branchesOfRepository(id);
    }

    @GetMapping("/projects/{key}/modules")
    List<CodeModule> modules(@PathVariable String key) {
        return queries.modules(projects.getByKey(key).id());
    }
}
