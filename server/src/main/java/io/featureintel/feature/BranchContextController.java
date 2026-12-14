package io.featureintel.feature;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class BranchContextController {

    private final BranchContextService contexts;

    BranchContextController(BranchContextService contexts) {
        this.contexts = contexts;
    }

    /** {@code repository} may be the registered name, local path or clone URL. */
    @GetMapping("/api/v1/context/branch")
    BranchContext resolve(@RequestParam String project, @RequestParam String repository, @RequestParam String branch) {
        return contexts.resolve(project, repository, branch);
    }
}
