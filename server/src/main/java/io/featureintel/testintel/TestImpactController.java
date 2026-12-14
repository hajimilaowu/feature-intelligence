package io.featureintel.testintel;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TestImpactController {

    private final TestImpactService tests;

    TestImpactController(TestImpactService tests) {
        this.tests = tests;
    }

    /** Tests worth running for one analysed integration change (the change's event id). */
    @GetMapping("/api/v1/changes/{eventId}/tests")
    TestPlan tests(@PathVariable long eventId) {
        return tests.plan(eventId);
    }
}
