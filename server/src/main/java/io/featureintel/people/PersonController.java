package io.featureintel.people;

import io.featureintel.project.ProjectService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
class PersonController {

    private final PersonService people;
    private final ProjectService projects;

    PersonController(PersonService people, ProjectService projects) {
        this.people = people;
        this.projects = projects;
    }

    @GetMapping("/api/v1/projects/{key}/people")
    List<Person> list(@PathVariable String key) {
        return people.list(projects.getByKey(key).id());
    }
}
