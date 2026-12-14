package io.featureintel.feature;

import io.featureintel.project.ProjectService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/projects/{project}/features")
class FeatureController {

    private final FeatureService features;
    private final ProjectService projects;

    FeatureController(FeatureService features, ProjectService projects) {
        this.features = features;
        this.projects = projects;
    }

    record AssignOwner(long personId) {
    }

    record LinkBranch(long repositoryId, @NotBlank String branch) {
    }

    record LinkModule(long moduleId) {
    }

    record AddDependency(@NotBlank String dependsOn, String description) {
    }

    record CaptureBaseline(String note) {
    }

    @GetMapping
    List<Feature> list(@PathVariable String project, @RequestParam(required = false) Long owner) {
        List<Feature> all = features.list(projects.getByKey(project).id());
        return owner == null ? all : all.stream().filter(f -> owner.equals(f.ownerPersonId())).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Feature create(@PathVariable String project, @RequestBody FeatureService.CreateFeature body) {
        return features.create(project, body);
    }

    @GetMapping("/{key}")
    FeatureDetail get(@PathVariable String project, @PathVariable String key) {
        return features.detail(project, key);
    }

    @PatchMapping("/{key}")
    Feature update(@PathVariable String project, @PathVariable String key,
                   @RequestHeader(value = "If-Match", required = false) Long version,
                   @RequestBody FeatureService.UpdateFeature body) {
        return features.update(project, key, body, version);
    }

    @PostMapping("/{key}/confirm")
    Feature confirm(@PathVariable String project, @PathVariable String key) {
        return features.confirm(project, key);
    }

    @PutMapping("/{key}/owner")
    Feature assignOwner(@PathVariable String project, @PathVariable String key, @RequestBody AssignOwner body) {
        return features.assignOwner(project, key, body.personId());
    }

    @PostMapping("/{key}/owner/confirm")
    Feature confirmOwner(@PathVariable String project, @PathVariable String key) {
        return features.confirmOwner(project, key);
    }

    @PostMapping("/{key}/branches")
    FeatureDetail linkBranch(@PathVariable String project, @PathVariable String key, @Valid @RequestBody LinkBranch body) {
        return features.linkBranch(project, key, body.repositoryId(), body.branch());
    }

    @DeleteMapping("/{key}/branches/{linkId}")
    FeatureDetail unlinkBranch(@PathVariable String project, @PathVariable String key, @PathVariable long linkId) {
        return features.unlinkBranch(project, key, linkId);
    }

    @PostMapping("/{key}/modules")
    FeatureDetail linkModule(@PathVariable String project, @PathVariable String key, @RequestBody LinkModule body) {
        return features.linkModule(project, key, body.moduleId());
    }

    @DeleteMapping("/{key}/modules/{linkId}")
    FeatureDetail unlinkModule(@PathVariable String project, @PathVariable String key, @PathVariable long linkId) {
        return features.unlinkModule(project, key, linkId);
    }

    @PostMapping("/{key}/dependencies")
    FeatureDetail addDependency(@PathVariable String project, @PathVariable String key, @Valid @RequestBody AddDependency body) {
        return features.addDependency(project, key, body.dependsOn(), body.description());
    }

    @DeleteMapping("/{key}/dependencies/{linkId}")
    FeatureDetail removeDependency(@PathVariable String project, @PathVariable String key, @PathVariable long linkId) {
        return features.removeDependency(project, key, linkId);
    }

    @PostMapping("/{key}/baselines")
    @ResponseStatus(HttpStatus.CREATED)
    FeatureDetail baseline(@PathVariable String project, @PathVariable String key, @RequestBody(required = false) CaptureBaseline body) {
        return features.captureBaseline(project, key, body == null ? null : body.note());
    }
}
