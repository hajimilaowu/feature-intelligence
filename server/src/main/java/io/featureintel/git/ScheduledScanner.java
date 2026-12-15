package io.featureintel.git;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Rescans every repository on a fixed delay ({@code fi.git.scan-interval}), so ownership stays current
 * even where no Git webhook is set up. A repository scanned within the last interval, for example by a
 * webhook, is skipped. One failing repository is logged and does not stop the others.
 */
@Configuration
@EnableScheduling
class ScheduledScanner implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(ScheduledScanner.class);

    private final GitQueries queries;
    private final ScanService scanService;
    private final Duration interval;
    private final Clock clock;

    @Autowired
    ScheduledScanner(GitQueries queries, ScanService scanService, GitProperties properties) {
        this(queries, scanService, properties.scanInterval(), Clock.systemUTC());
    }

    ScheduledScanner(GitQueries queries, ScanService scanService, Duration interval, Clock clock) {
        this.queries = queries;
        this.scanService = scanService;
        this.interval = interval;
        this.clock = clock;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        if (!interval.isPositive()) {
            log.info("Scheduled scanning is off (fi.git.scan-interval = {})", interval);
            return;
        }
        // Wait one interval before the first run: startup and webhooks already cover the first scan.
        registrar.addFixedDelayTask(new FixedDelayTask(this::scanAll, interval, interval));
        log.info("Scheduled scanning every {}", interval);
    }

    /** Scans each repository that was not scanned within the last interval; returns how many were scanned. */
    int scanAll() {
        Instant due = clock.instant().minus(interval);
        int scanned = 0;
        for (CodeRepository repo : queries.allRepositories()) {
            if (repo.lastScannedAt() != null && repo.lastScannedAt().isAfter(due)) {
                continue;
            }
            try {
                scanService.scan(repo.id());
                scanned++;
            } catch (RuntimeException e) {
                log.warn("Scheduled scan of {} failed: {}", repo.name(), e.getMessage(), e);
            }
        }
        return scanned;
    }
}
