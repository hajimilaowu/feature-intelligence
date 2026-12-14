package io.featureintel.ownership;

import io.featureintel.project.ProjectService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
class OwnershipController {

    private final OwnershipService ownership;
    private final ProjectService projects;

    OwnershipController(OwnershipService ownership, ProjectService projects) {
        this.ownership = ownership;
        this.projects = projects;
    }

    record AssignMaintainer(long personId) {
    }

    @GetMapping("/projects/{key}/ownership")
    List<ModuleOwnership> forProject(@PathVariable String key) {
        return ownership.forProject(projects.getByKey(key).id());
    }

    @GetMapping("/modules/{id}/ownership")
    List<ModuleOwnership> forModule(@PathVariable long id) {
        return ownership.forModules(List.of(id));
    }

    @PostMapping("/ownership/{id}/confirm")
    ModuleOwnership confirm(@PathVariable long id) {
        return ownership.confirm(id);
    }

    @PostMapping("/ownership/{id}/reject")
    ModuleOwnership reject(@PathVariable long id) {
        return ownership.reject(id);
    }

    @PutMapping("/modules/{id}/maintainer")
    ModuleOwnership assign(@PathVariable long id, @RequestBody AssignMaintainer body) {
        return ownership.assignMaintainer(id, body.personId());
    }
}
