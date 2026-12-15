package io.featureintel.knowledge;

import io.featureintel.shared.BadRequestException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
class LookupController {

    static final int MAX_QUESTION = 8000;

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

    record Question(String q) {
    }

    /** The same lookup for long questions, such as a pasted stack trace that would not fit in a URL. */
    @PostMapping("/api/v1/projects/{key}/lookup")
    LookupResult lookupLong(@PathVariable String key, @RequestBody Question body) {
        String q = body == null || body.q() == null ? "" : body.q();
        if (q.isBlank() || q.length() > MAX_QUESTION) {
            throw new BadRequestException("说一个功能、类名、接口路径或工单号，或者贴一段报错（最多 " + MAX_QUESTION + " 个字符）");
        }
        return lookup.lookup(key, q);
    }

    /** Example questions built from this project's own features, modules and classes. */
    @GetMapping("/api/v1/projects/{key}/lookup/examples")
    List<String> examples(@PathVariable String key) {
        return lookup.examples(key);
    }
}
