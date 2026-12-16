package io.featureintel.progress;

import io.featureintel.feature.FeatureService;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.security.CurrentUser;
import io.featureintel.shared.ForbiddenException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
class ProgressController {

    record RecordRequest(String summary, String reason, String requestedBy, String requirementVersion, Long actorPersonId) {
    }

    record RetractRequest(String note, Long actorPersonId) {
    }

    private final ProjectService projects;
    private final FeatureService features;
    private final ProgressService progress;
    private final RequirementService requirements;
    private final CurrentUser currentUser;
    private final PersonService people;

    ProgressController(ProjectService projects, FeatureService features, ProgressService progress,
                       RequirementService requirements, CurrentUser currentUser, PersonService people) {
        this.projects = projects;
        this.features = features;
        this.progress = progress;
        this.requirements = requirements;
        this.currentUser = currentUser;
        this.people = people;
    }

    @GetMapping("/projects/{key}/features/{featureKey}/progress")
    List<ProgressEntry> progress(@PathVariable String key, @PathVariable String featureKey,
                                 @RequestParam(defaultValue = "50") int limit) {
        Project project = projects.getByKey(key);
        return progress.ofFeature(features.get(project.id(), featureKey).id(), limit);
    }

    @GetMapping("/projects/{key}/features/{featureKey}/requirement-changes")
    List<RequirementChange> requirementChanges(@PathVariable String key, @PathVariable String featureKey,
                                               @RequestParam(defaultValue = "50") int limit) {
        Project project = projects.getByKey(key);
        return requirements.ofFeature(features.get(project.id(), featureKey).id(), limit);
    }

    /** Records a requirement change by hand (product managers and testers use the web page, developers their AI). */
    @PostMapping("/projects/{key}/features/{featureKey}/requirement-changes")
    RequirementChange record(@PathVariable String key, @PathVariable String featureKey, @RequestBody RecordRequest request) {
        Long actor = actor(projects.getByKey(key).id(), request.actorPersonId());
        return requirements.record(key, featureKey, new RequirementService.NewChange(request.summary(), request.reason(),
                request.requestedBy(), request.requirementVersion()), actor, "MANUAL", null);
    }

    @PostMapping("/requirement-changes/{id}/retract")
    RequirementChange retract(@PathVariable long id, @RequestBody RetractRequest request) {
        RequirementChange c = requirements.get(id);
        return requirements.retract(id, request.note(), actor(c.projectId(), request.actorPersonId()));
    }

    /** Signed in: always the signed-in person. Without sign-in (demos): whoever the page says, if anyone. */
    private Long actor(long projectId, Long requested) {
        if (!currentUser.loginRequired()) {
            return requested;
        }
        return currentUser.get().flatMap(u -> people.byEmail(projectId, u.email())).map(Person::id)
                .orElseThrow(() -> new ForbiddenException("你的登录邮箱还没有出现在这个项目的提交里"));
    }
}
