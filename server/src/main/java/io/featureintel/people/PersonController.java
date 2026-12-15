package io.featureintel.people;

import io.featureintel.project.ProjectService;
import io.featureintel.security.CurrentUser;
import io.featureintel.shared.ForbiddenException;
import io.featureintel.shared.NotFoundException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
class PersonController {

    private final PersonService people;
    private final ProjectService projects;
    private final CurrentUser currentUser;

    PersonController(PersonService people, ProjectService projects, CurrentUser currentUser) {
        this.people = people;
        this.projects = projects;
        this.currentUser = currentUser;
    }

    /**
     * The signed-in person within the project, matched by the email the identity provider gives against commit
     * emails. 404 when people do not sign in, or when nobody in the project commits with that email yet.
     */
    @GetMapping("/api/v1/projects/{key}/me")
    Person me(@PathVariable String key) {
        long projectId = projects.getByKey(key).id();
        CurrentUser.SignedIn user = currentUser.get()
                .orElseThrow(() -> new NotFoundException("Nobody is signed in"));
        return people.byEmail(projectId, user.email())
                .orElseThrow(() -> new NotFoundException("No commits in this project use " + user.email() + " yet"));
    }

    @GetMapping("/api/v1/projects/{key}/people")
    List<Person> list(@PathVariable String key) {
        return people.list(projects.getByKey(key).id());
    }

    record ContactRequest(String chatHandle) {
    }

    /** What the team's work chat is called, so pages can say "在企业微信里私信". */
    @GetMapping("/api/v1/contact")
    java.util.Map<String, Object> contactSettings() {
        return java.util.Map.of("chatName", people.chatName());
    }

    /** Sets the person's own work-chat handle. When people sign in, only for yourself. */
    @PutMapping("/api/v1/projects/{key}/people/{id}/contact")
    Person setContact(@PathVariable String key, @PathVariable long id, @RequestBody ContactRequest request) {
        long projectId = projects.getByKey(key).id();
        Person target = people.get(id);
        if (target.projectId() != projectId) {
            throw new NotFoundException("Person not found: " + id);
        }
        if (currentUser.loginRequired()) {
            Person me = currentUser.get().flatMap(u -> people.byEmail(projectId, u.email()))
                    .orElseThrow(() -> new ForbiddenException("你的登录邮箱还没有出现在这个项目的提交里"));
            if (me.id() != id) {
                throw new ForbiddenException("只能设置自己的联系方式");
            }
        }
        return people.setChatHandle(id, request == null ? null : request.chatHandle());
    }
}
