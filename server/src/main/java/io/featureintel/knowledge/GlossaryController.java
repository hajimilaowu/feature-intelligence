package io.featureintel.knowledge;

import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/projects/{key}/glossary")
class GlossaryController {

    record AddRequest(String term, String target) {
    }

    private final GlossaryService glossary;
    private final CurrentUser currentUser;
    private final PersonService people;
    private final ProjectService projects;

    GlossaryController(GlossaryService glossary, CurrentUser currentUser, PersonService people, ProjectService projects) {
        this.glossary = glossary;
        this.currentUser = currentUser;
        this.people = people;
        this.projects = projects;
    }

    @GetMapping
    List<GlossaryService.Term> list(@PathVariable String key) {
        return glossary.list(key);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    GlossaryService.Term add(@PathVariable String key, @RequestBody AddRequest request) {
        Long me = currentUser.get().flatMap(u -> people.byEmail(projects.getByKey(key).id(), u.email()))
                .map(Person::id).orElse(null);
        return glossary.add(key, request.term(), request.target(), me);
    }

    @DeleteMapping("/{id}")
    void remove(@PathVariable String key, @PathVariable long id) {
        glossary.remove(key, id);
    }
}
