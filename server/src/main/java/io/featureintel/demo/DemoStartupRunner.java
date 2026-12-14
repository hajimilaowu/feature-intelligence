package io.featureintel.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "fi.demo", name = "bootstrap-on-start", havingValue = "true")
class DemoStartupRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoStartupRunner.class);

    private final DemoBootstrapService demo;

    DemoStartupRunner(DemoBootstrapService demo) {
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo.exists()) {
            var summary = demo.bootstrap(false);
            log.info("Demo project '{}' created with {} features", summary.projectKey(), summary.features());
        }
    }
}
