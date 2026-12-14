package io.featureintel.ownership;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class OwnershipScorerTest {

    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    static final long MODULE = 1;
    static final long ALICE = 10, BOB = 20, CAROL = 30;

    final OwnershipScorer scorer = new OwnershipScorer(180, NOW);

    static OwnershipScorer.Change change(long person, int daysAgo, int lines) {
        return new OwnershipScorer.Change(MODULE, person, "sha" + person + daysAgo, NOW.minus(Duration.ofDays(daysAgo)), lines);
    }

    @Test
    void recentHeavyContributorBeatsStaleCodeowner() {
        var codeowners = Map.of(MODULE, new OwnershipScorer.CodeownersMatch(MODULE, "CODEOWNERS", 3, "/limit/", List.of(ALICE), List.of()));
        var changes = List.of(change(ALICE, 400, 50), change(BOB, 5, 40), change(BOB, 20, 40), change(BOB, 40, 40));
        var results = scorer.score(List.of(MODULE), changes, List.of(), codeowners, Map.of(), Map.of());

        assertThat(role(results, OwnershipRole.MAINTAINER).personId()).isEqualTo(BOB);
        assertThat(role(results, OwnershipRole.CODEOWNER).personId()).isEqualTo(ALICE);
        assertThat(role(results, OwnershipRole.RECENT_MODIFIER).personId()).isEqualTo(BOB);
        // Evidence explains the score.
        var maintainer = role(results, OwnershipRole.MAINTAINER);
        assertThat(maintainer.evidence()).containsEntry("commits", 3).containsKey("lastCommitSha").containsKey("components");
    }

    @Test
    void codeownersBreaksTieBetweenEqualContributors() {
        var codeowners = Map.of(MODULE, new OwnershipScorer.CodeownersMatch(MODULE, "CODEOWNERS", 1, "*", List.of(CAROL), List.of()));
        var changes = List.of(change(BOB, 10, 20), change(CAROL, 10, 20));
        var results = scorer.score(List.of(MODULE), changes, List.of(), codeowners, Map.of(), Map.of());
        assertThat(role(results, OwnershipRole.MAINTAINER).personId()).isEqualTo(CAROL);
    }

    @Test
    void reviewsCount() {
        var reviews = List.of(new OwnershipScorer.Review(MODULE, CAROL, "x", NOW.minus(Duration.ofDays(1))));
        var results = scorer.score(List.of(MODULE), List.of(change(BOB, 1, 10)), reviews, Map.of(), Map.of(), Map.of());
        assertThat(role(results, OwnershipRole.REVIEWER).personId()).isEqualTo(CAROL);
        assertThat(results).anySatisfy(r -> {
            assertThat(r.role()).isEqualTo(OwnershipRole.CONTRIBUTOR);
            assertThat(r.personId()).isEqualTo(CAROL);
        });
    }

    @Test
    void rejectedPersonIsNeverInferredAsMaintainer() {
        var changes = List.of(change(BOB, 1, 100), change(ALICE, 1, 10));
        var results = scorer.score(List.of(MODULE), changes, List.of(), Map.of(), Map.of(MODULE, Set.of(BOB)), Map.of());
        assertThat(role(results, OwnershipRole.MAINTAINER).personId()).isEqualTo(ALICE);
    }

    @Test
    void confirmedMaintainerSuppressesInference() {
        var results = scorer.score(List.of(MODULE), List.of(change(BOB, 1, 100)), List.of(), Map.of(), Map.of(), Map.of(MODULE, ALICE));
        assertThat(results).noneMatch(r -> r.role() == OwnershipRole.MAINTAINER);
    }

    @Test
    void decayHalvesAfterHalfLife() {
        assertThat(scorer.decay(NOW)).isEqualTo(1.0);
        assertThat(scorer.decay(NOW.minus(Duration.ofDays(180)))).isEqualTo(0.5, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void emptyModuleHasNoOwners() {
        assertThat(scorer.score(List.of(MODULE), List.of(), List.of(), Map.of(), Map.of(), Map.of())).isEmpty();
    }

    private static OwnershipScorer.Result role(List<OwnershipScorer.Result> results, OwnershipRole role) {
        return results.stream().filter(r -> r.role() == role).findFirst().orElseThrow();
    }
}
