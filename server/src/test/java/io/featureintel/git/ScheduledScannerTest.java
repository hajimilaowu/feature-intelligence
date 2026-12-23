package io.featureintel.git;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScheduledScannerTest {

    private static final Instant NOW = Instant.parse("2026-12-15T06:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final GitQueries queries = mock(GitQueries.class);
    private final ScanService scanService = mock(ScanService.class);

    private static CodeRepository repo(long id, Instant lastScannedAt) {
        return new CodeRepository(id, 1, "repo-" + id, "https://example.com/repo-" + id + ".git", "/tmp/repo-" + id,
                "develop", List.of("develop"), lastScannedAt, null);
    }

    @Test
    void scansRepositoriesThatAreDueAndSkipsRecentOnes() {
        when(queries.allRepositories()).thenReturn(List.of(
                repo(1, null),
                repo(2, NOW.minus(Duration.ofMinutes(30))),
                repo(3, NOW.minus(Duration.ofMinutes(2)))));
        ScheduledScanner scanner = new ScheduledScanner(queries, scanService, Duration.ofMinutes(10), CLOCK);

        assertThat(scanner.scanAll()).isEqualTo(2);
        verify(scanService).scan(1);
        verify(scanService).scan(2);
        verify(scanService, never()).scan(3);
    }

    @Test
    void oneFailingRepositoryDoesNotStopTheOthers() {
        when(queries.allRepositories()).thenReturn(List.of(repo(1, null), repo(2, null)));
        when(scanService.scan(1)).thenThrow(new IllegalStateException("remote unreachable"));
        ScheduledScanner scanner = new ScheduledScanner(queries, scanService, Duration.ofMinutes(10), CLOCK);

        assertThat(scanner.scanAll()).isEqualTo(1);
        verify(scanService).scan(2);
    }

    @Test
    void registersAFixedDelayTaskOnlyWhenTheIntervalIsPositive() {
        ScheduledTaskRegistrar on = new ScheduledTaskRegistrar();
        new ScheduledScanner(queries, scanService, Duration.ofMinutes(10), CLOCK).configureTasks(on);
        assertThat(on.getFixedDelayTaskList()).hasSize(1);
        assertThat(on.getFixedDelayTaskList().getFirst().getIntervalDuration()).isEqualTo(Duration.ofMinutes(10));
        assertThat(on.getFixedDelayTaskList().getFirst().getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(10));

        ScheduledTaskRegistrar off = new ScheduledTaskRegistrar();
        new ScheduledScanner(queries, scanService, Duration.ZERO, CLOCK).configureTasks(off);
        assertThat(off.getFixedDelayTaskList()).isEmpty();
        verify(scanService, never()).scan(anyLong());
    }

    @Test
    void missingIntervalMeansOff() {
        assertThat(new GitProperties(null, null, null, null, false).scheduledScanEnabled()).isFalse();
        assertThat(new GitProperties(null, null, null, Duration.ofMinutes(5), false).scheduledScanEnabled()).isTrue();
    }
}
