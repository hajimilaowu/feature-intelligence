package io.featureintel.impact;

import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.ScanReport;
import io.featureintel.git.ScanService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.GitUrls;
import io.featureintel.shared.NotFoundException;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Receives push and CI events. Payloads from GitHub, GitLab and a simple generic format are understood.
 * A push only triggers a rescan; whether anyone is notified is decided by the scan (integration branches only).
 */
@RestController
@RequestMapping("/api/v1/webhooks")
class WebhookController {

    record GitHookResult(List<ScanReport> scanned) {
    }

    private final GitQueries git;
    private final ScanService scans;
    private final CiStatusService ci;

    WebhookController(GitQueries git, ScanService scans, CiStatusService ci) {
        this.git = git;
        this.scans = scans;
        this.ci = ci;
    }

    @PostMapping("/git")
    GitHookResult push(@RequestBody Map<String, Object> payload,
                       @RequestHeader(value = "X-GitHub-Event", required = false) String githubEvent) {
        if ("ping".equals(githubEvent)) { // sent once when a GitHub webhook is created
            return new GitHookResult(List.of());
        }
        List<CodeRepository> repos = locate(payload);
        return new GitHookResult(repos.stream().map(r -> scans.scan(r.id())).toList());
    }

    @PostMapping("/ci")
    Views.CiCheck ci(@RequestBody Map<String, Object> payload) {
        String sha;
        String name;
        String state;
        String url;
        Map<String, Object> checkRun = map(payload.get("check_run"));
        Map<String, Object> attributes = map(payload.get("object_attributes"));
        if (checkRun != null) { // GitHub check_run
            sha = str(checkRun.get("head_sha"));
            name = str(checkRun.get("name"));
            state = checkRun.get("conclusion") != null ? str(checkRun.get("conclusion")) : str(checkRun.get("status"));
            url = str(checkRun.get("html_url"));
        } else if (attributes != null && "pipeline".equals(payload.get("object_kind"))) { // GitLab pipeline
            sha = str(attributes.get("sha"));
            name = "gitlab-pipeline";
            state = str(attributes.get("status"));
            url = str(attributes.get("url"));
        } else { // generic, or GitHub commit status
            sha = str(payload.get("sha"));
            name = str(payload.getOrDefault("name", payload.get("context")));
            state = str(payload.get("state"));
            url = str(payload.getOrDefault("url", payload.get("target_url")));
        }
        List<CodeRepository> repos = locate(payload);
        if (repos.size() > 1) {
            throw new BadRequestException("The repository matches more than one registered repository");
        }
        return ci.record(repos.getFirst().id(), sha, name, state, url);
    }

    /** Finds registered repositories by remote URL, local path or (generic payloads) name. */
    private List<CodeRepository> locate(Map<String, Object> payload) {
        Set<String> candidates = new LinkedHashSet<>();
        Object repository = payload.get("repository");
        if (repository instanceof String s) {
            candidates.add(s);
        }
        for (Map<String, Object> m : Arrays.asList(map(repository), map(payload.get("project")))) {
            if (m != null) {
                for (String k : List.of("clone_url", "ssh_url", "git_url", "html_url", "url", "git_http_url", "git_ssh_url", "web_url")) {
                    if (m.get(k) instanceof String s && !s.isBlank()) {
                        candidates.add(s);
                    }
                }
            }
        }
        if (candidates.isEmpty()) {
            throw new BadRequestException("The payload names no repository");
        }
        List<CodeRepository> all = git.allRepositories();
        Set<String> wanted = new HashSet<>();
        candidates.forEach(c -> wanted.add(GitUrls.normalizeRemote(c)));
        List<CodeRepository> found = all.stream().filter(r -> wanted.contains(GitUrls.normalizeRemote(r.location()))).toList();
        if (found.isEmpty() && repository instanceof String name) {
            found = all.stream().filter(r -> r.name().equalsIgnoreCase(name.trim())).toList();
            if (found.size() > 1) { // names are only unique within a project; a webhook must not scan someone else's
                throw new BadRequestException("More than one registered repository is named " + name.trim()
                        + "; send its remote URL instead");
            }
        }
        if (found.isEmpty()) {
            throw new NotFoundException("No registered repository matches " + candidates.iterator().next());
        }
        return found;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
