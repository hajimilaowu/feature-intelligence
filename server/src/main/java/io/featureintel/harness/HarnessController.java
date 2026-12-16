package io.featureintel.harness;

import io.featureintel.knowledge.LookupResult;
import io.featureintel.knowledge.LookupService;
import io.featureintel.knowledge.LookupText;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.ProjectService;
import io.featureintel.security.CurrentUser;
import io.featureintel.security.TokenIdentity;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.ForbiddenException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
class HarnessController {

    private final HarnessService harness;
    private final LookupService lookups;
    private final CurrentUser currentUser;
    private final PersonService people;
    private final ProjectService projects;
    private final TokenIdentity identity;

    HarnessController(HarnessService harness, LookupService lookups, CurrentUser currentUser, PersonService people,
                      ProjectService projects, TokenIdentity identity) {
        this.identity = identity;
        this.harness = harness;
        this.lookups = lookups;
        this.currentUser = currentUser;
        this.people = people;
        this.projects = projects;
    }

    /** Called by the local fi-hook adapter for every hook event. Always fast; never blocks the AI tool. */
    @PostMapping("/harness/hooks")
    HookResponse hook(@RequestBody HookRequest request) {
        return harness.handle(request.withUserEmail(identity.effectiveEmail(request.userEmail(), false)));
    }

    /** The context a session would receive now, without recording a session. */
    @PostMapping("/harness/context")
    HookResponse context(@RequestBody HookRequest request) {
        return harness.preview(request.withUserEmail(identity.effectiveEmail(request.userEmail(), false)));
    }

    /**
     * "Who do I message about this?" from the command line or inside an AI coding tool. The project comes from the
     * repository the question is asked in; the answer comes as plain text ready to print, and as data.
     *
     * @param project    optional project key
     * @param repository the local clone the question was asked in, if any
     * @param question   a feature or business name, a class, an API path, a ticket id or a pasted stack trace
     */
    record LookupRequest(String project, HookRequest.Repo repository, String question) {
    }

    record LookupAnswer(String project, String text, LookupResult result) {
    }

    @PostMapping("/harness/lookup")
    LookupAnswer lookup(@RequestBody LookupRequest request) {
        if (request.question() == null || request.question().isBlank() || request.question().length() > 8000) {
            throw new BadRequestException("说一个功能、类名、接口路径或工单号，或者贴一段报错");
        }
        String key = harness.projectFor(request.project(), request.repository());
        LookupResult result = lookups.lookup(key, request.question());
        return new LookupAnswer(key, LookupText.render(result), result);
    }

    /**
     * "What do I need to follow up on?" from an AI tool or the command line: the caller's open impact notifications.
     * The caller is the person whose git email the local adapter sends, like for hook events.
     */
    record ImpactsRequest(String project, HookRequest.Repo repository, String userEmail, String status, String note) {
    }

    @PostMapping("/harness/impacts")
    HarnessService.ImpactsAnswer impacts(@RequestBody ImpactsRequest request) {
        return harness.impacts(request.project(), request.repository(), identity.effectiveEmail(request.userEmail(), true));
    }

    /** Moves one of the caller's own notifications; kept in its history as done from an AI tool. */
    @PostMapping("/harness/impacts/{id}")
    HarnessService.ImpactsAnswer updateImpact(@PathVariable long id, @RequestBody ImpactsRequest request) {
        if (request.note() != null && request.note().length() > 2000) {
            throw new BadRequestException("note is longer than 2000 characters");
        }
        return harness.updateImpact(request.project(), request.repository(),
                identity.effectiveEmail(request.userEmail(), true), id, request.status(), request.note());
    }

    /** A progress note written by the developer's AI tool (done, next, blockers, decisions). */
    @PostMapping("/harness/progress")
    HarnessService.NoteAnswer progress(@RequestBody HarnessService.NoteRequest request) {
        return harness.recordProgress(request.withUserEmail(identity.effectiveEmail(request.userEmail(), true)));
    }

    /** A requirement change the developer confirmed in their AI tool. */
    @PostMapping("/harness/requirement-changes")
    HarnessService.NoteAnswer requirementChange(@RequestBody HarnessService.NoteRequest request) {
        return harness.recordRequirementChange(request.withUserEmail(identity.effectiveEmail(request.userEmail(), true)));
    }

    /**
     * AI sessions are a developer's own working history. With sign-in on, each person sees only their own, so the
     * product never becomes a way to watch how others work.
     */
    @GetMapping("/projects/{key}/harness/sessions")
    List<SessionView> sessions(@PathVariable String key, @RequestParam(required = false) String feature,
                               @RequestParam(required = false) Long person, @RequestParam(defaultValue = "20") int limit) {
        if (currentUser.loginRequired()) {
            long projectId = projects.getByKey(key).id();
            Person me = currentUser.get().flatMap(u -> people.byEmail(projectId, u.email()))
                    .orElseThrow(() -> new ForbiddenException("你的登录邮箱还没有出现在这个项目的提交里"));
            if (person != null && person != me.id()) {
                throw new ForbiddenException("只能看自己的 AI 会话");
            }
            person = me.id();
        }
        return harness.sessions(key, feature, person, limit);
    }

    /** Serves the hook adapter so a developer can install it with one command. */
    @GetMapping(value = "/harness/fi-hook.py")
    ResponseEntity<String> hookScript() throws IOException {
        var resource = new ClassPathResource("integrations/fi-hook.py");
        String body = resource.getContentAsString(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "x-python", StandardCharsets.UTF_8))
                .header("Content-Disposition", "inline; filename=fi-hook.py")
                .body(body);
    }
}
