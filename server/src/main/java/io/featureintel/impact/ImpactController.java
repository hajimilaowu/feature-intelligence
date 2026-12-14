package io.featureintel.impact;

import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.security.CurrentUser;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.ForbiddenException;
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
    private final CurrentUser currentUser;
    private final PersonService people;

    ImpactController(ProjectService projects, ChangeQueries changes, NotificationService notifications,
                     CurrentUser currentUser, PersonService people) {
        this.projects = projects;
        this.changes = changes;
        this.notifications = notifications;
        this.currentUser = currentUser;
        this.people = people;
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
        Long actor = request.actorPersonId();
        if (currentUser.loginRequired()) {
            // Signed in: act as that person, and only on one's own notifications.
            Views.NotificationView n = notifications.get(id);
            Person me = currentUser.get()
                    .flatMap(u -> people.byEmail(notifications.projectOf(id), u.email()))
                    .orElseThrow(() -> new ForbiddenException("你的登录邮箱还没有出现在这个项目的提交里，不能处理通知"));
            if (n.recipient() == null || n.recipient().id() != me.id()) {
                throw new ForbiddenException("只能处理发给自己的通知");
            }
            actor = me.id();
        }
        return notifications.transition(id, parse(request.status()), request.note(), actor, version(ifMatch));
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
