package io.featureintel.people;

import io.featureintel.project.ProjectService;
import io.featureintel.security.CurrentUser;
import io.featureintel.shared.NotFoundException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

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
}
