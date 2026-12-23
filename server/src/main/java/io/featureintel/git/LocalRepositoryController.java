package io.featureintel.git;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@ConditionalOnProperty(name = "fi.local", havingValue = "true")
class LocalRepositoryController {

    private final LocalRepositoryFinder finder;

    LocalRepositoryController(LocalRepositoryFinder finder) {
        this.finder = finder;
    }

    @GetMapping("/api/v1/local/repositories")
    List<LocalRepositoryFinder.Found> find(@RequestParam String folder) {
        return finder.find(folder);
    }
}
