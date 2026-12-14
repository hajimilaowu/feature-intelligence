package io.featureintel.impact;

import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1")
class ImpactController {

    record TransitionRequest(String status, String note, Long actorPersonId) {
    }

    private final ProjectService projects;
    private final ChangeQueries changes;
    private final NotificationService notifications;

    ImpactController(ProjectService projects, ChangeQueries changes, NotificationService notifications) {
        this.projects = projects;
        this.changes = changes;
        this.notifications = notifications;
    }

    /** Changes merged into integration branches, newest first, with CI state and notification counts. */
    @GetMapping("/projects/{key}/changes")
    List<Views.ChangeView> changes(@PathVariable String key, @RequestParam(defaultValue = "30") int limit) {
        return changes.recent(projects.getByKey(key).id(), Math.max(1, Math.min(limit, 200)));
    }

    @GetMapping("/projects/{key}/notifications")
    List<Views.NotificationView> notifications(@PathVariable String key, @RequestParam(required = false) Long recipient,
                                               @RequestParam(required = false) String status,
                                               @RequestParam(defaultValue = "100") int limit) {
        return notifications.list(projects.getByKey(key).id(), recipient, parse(status), limit);
    }

    @GetMapping("/notifications/{id}")
    Views.NotificationView notification(@PathVariable long id) {
        return notifications.get(id);
    }

    @PatchMapping("/notifications/{id}")
    Views.NotificationView transition(@PathVariable long id, @RequestBody TransitionRequest request,
                                      @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        return notifications.transition(id, parse(request.status()), request.note(), request.actorPersonId(), version(ifMatch));
    }

    @GetMapping("/notifications/{id}/history")
    List<Views.Transition> history(@PathVariable long id) {
        return notifications.history(id);
    }

    private static NotificationStatus parse(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return NotificationStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown status " + status);
        }
    }

    private static Long version(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            return null;
        }
        String v = ifMatch.trim().replaceFirst("^W/", "").replace("\"", "");
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new BadRequestException("If-Match must be the notification version");
        }
    }
}
