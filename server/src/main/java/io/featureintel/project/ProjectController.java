package io.featureintel.project;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/projects")
class ProjectController {

    private final ProjectService projects;

    ProjectController(ProjectService projects) {
        this.projects = projects;
    }

    record CreateProject(@NotBlank String key, @NotBlank String name, String description) {
    }

    record CreateDomain(@NotBlank String name, Integer sortOrder) {
    }

    @GetMapping
    List<Project> list() {
        return projects.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Project create(@Valid @RequestBody CreateProject body) {
        return projects.create(body.key(), body.name(), body.description());
    }

    @GetMapping("/{key}")
    Project get(@PathVariable String key) {
        return projects.getByKey(key);
    }

    @GetMapping("/{key}/domains")
    List<BusinessDomain> domains(@PathVariable String key) {
        return projects.domains(projects.getByKey(key).id());
    }

    @PostMapping("/{key}/domains")
    @ResponseStatus(HttpStatus.CREATED)
    BusinessDomain createDomain(@PathVariable String key, @Valid @RequestBody CreateDomain body) {
        return projects.ensureDomain(projects.getByKey(key).id(), body.name(),
                body.sortOrder() == null ? 100 : body.sortOrder());
    }
}
