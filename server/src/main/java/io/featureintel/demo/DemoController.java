package io.featureintel.demo;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(prefix = "fi.demo", name = "enabled", havingValue = "true")
class DemoController {

    private final DemoBootstrapService demo;

    DemoController(DemoBootstrapService demo) {
        this.demo = demo;
    }

    @PostMapping("/api/v1/demo/bootstrap")
    DemoBootstrapService.DemoSummary bootstrap(@RequestParam(defaultValue = "false") boolean reset) {
        return demo.bootstrap(reset);
    }
}
