package io.featureintel.knowledge;

import io.featureintel.shared.BadRequestException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
class LookupController {

    private final LookupService lookup;

    LookupController(LookupService lookup) {
        this.lookup = lookup;
    }

    /** Free-text lookup: "谁负责 TradeLedgerService", "最近谁改了 limit", "谁依赖 FT-006". */
    @GetMapping("/api/v1/projects/{key}/lookup")
    LookupResult lookup(@PathVariable String key, @RequestParam String q) {
        if (q.isBlank() || q.length() > 200) {
            throw new BadRequestException("q must be 1 to 200 characters");
        }
        return lookup.lookup(key, q);
    }

    /** Example questions built from this project's own features, modules and classes. */
    @GetMapping("/api/v1/projects/{key}/lookup/examples")
    List<String> examples(@PathVariable String key) {
        return lookup.examples(key);
    }
}
