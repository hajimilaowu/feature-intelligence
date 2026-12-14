package io.featureintel.harness;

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

    HarnessController(HarnessService harness) {
        this.harness = harness;
    }

    /** Called by the local fi-hook adapter for every hook event. Always fast; never blocks the AI tool. */
    @PostMapping("/harness/hooks")
    HookResponse hook(@RequestBody HookRequest request) {
        return harness.handle(request);
    }

    /** The context a session would receive now, without recording a session. */
    @PostMapping("/harness/context")
    HookResponse context(@RequestBody HookRequest request) {
        return harness.preview(request);
    }

    @GetMapping("/projects/{key}/harness/sessions")
    List<SessionView> sessions(@PathVariable String key, @RequestParam(required = false) String feature,
                               @RequestParam(required = false) Long person, @RequestParam(defaultValue = "20") int limit) {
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
