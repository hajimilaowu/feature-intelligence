package io.featureintel.ownership;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Pure owner-inference scoring. For each module and person:
 * <pre>
 * score = W_CODEOWNERS * codeowners + W_CONTRIBUTION * contribution + W_REVIEW * review
 * </pre>
 * contribution and review are recency-decayed sums normalised to the module maximum.
 * See docs/ARCHITECTURE.md §4.4.
 */
public final class OwnershipScorer {

    public static final double W_CODEOWNERS = 0.35;
    public static final double W_CONTRIBUTION = 0.45;
    public static final double W_REVIEW = 0.20;
    public static final double MIN_CONTRIBUTOR_SCORE = 0.05;

    public record Change(long moduleId, long personId, String sha, Instant at, int lines) {
    }

    public record Review(long moduleId, long personId, String sha, Instant at) {
    }

    /** CODEOWNERS rule that applies to a module, with owners resolved to people where possible. */
    public record CodeownersMatch(long moduleId, String file, int line, String pattern, List<Long> personIds, List<String> unresolved) {
    }

    public record Result(long moduleId, long personId, OwnershipRole role, double score, Map<String, Object> evidence) {
    }

    private final double halfLifeDays;
    private final Instant now;

    public OwnershipScorer(double halfLifeDays, Instant now) {
        this.halfLifeDays = halfLifeDays;
        this.now = now;
    }

    /**
     * @param excludedMaintainers per module, people a human rejected as maintainer
     * @param confirmedMaintainer per module, a human-confirmed maintainer (no MAINTAINER is inferred then)
     */
    public List<Result> score(Collection<Long> moduleIds, List<Change> changes, List<Review> reviews,
                              Map<Long, CodeownersMatch> codeowners, Map<Long, Set<Long>> excludedMaintainers,
                              Map<Long, Long> confirmedMaintainer) {
        Map<Long, List<Change>> changesByModule = group(changes, Change::moduleId);
        Map<Long, List<Review>> reviewsByModule = group(reviews, Review::moduleId);
        List<Result> results = new ArrayList<>();

        for (long moduleId : moduleIds) {
            List<Change> mc = changesByModule.getOrDefault(moduleId, List.of());
            List<Review> mr = reviewsByModule.getOrDefault(moduleId, List.of());
            CodeownersMatch co = codeowners.get(moduleId);

            Map<Long, double[]> contribution = new HashMap<>(); // [decayed, commits, lines]
            Map<Long, Change> latestByPerson = new HashMap<>();
            for (Change c : mc) {
                double[] acc = contribution.computeIfAbsent(c.personId(), k -> new double[3]);
                acc[0] += Math.log1p(c.lines()) * decay(c.at());
                acc[1] += 1;
                acc[2] += c.lines();
                latestByPerson.merge(c.personId(), c, (a, b) -> a.at().isAfter(b.at()) ? a : b);
            }
            Map<Long, double[]> review = new HashMap<>(); // [decayed, count]
            for (Review r : mr) {
                double[] acc = review.computeIfAbsent(r.personId(), k -> new double[2]);
                acc[0] += decay(r.at());
                acc[1] += 1;
            }
            double maxContribution = contribution.values().stream().mapToDouble(a -> a[0]).max().orElse(0);
            double maxReview = review.values().stream().mapToDouble(a -> a[0]).max().orElse(0);

            Set<Long> candidates = new TreeSet<>();
            candidates.addAll(contribution.keySet());
            candidates.addAll(review.keySet());
            if (co != null) {
                candidates.addAll(co.personIds());
            }

            record Candidate(long personId, double score, Map<String, Object> evidence) {
            }
            List<Candidate> ranked = new ArrayList<>();
            for (long personId : candidates) {
                double o = co != null && co.personIds().contains(personId) ? 1.0 : 0.0;
                double[] ca = contribution.get(personId);
                double[] ra = review.get(personId);
                double c = ca == null || maxContribution == 0 ? 0 : ca[0] / maxContribution;
                double r = ra == null || maxReview == 0 ? 0 : ra[0] / maxReview;
                double score = round(W_CODEOWNERS * o + W_CONTRIBUTION * c + W_REVIEW * r);
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("components", Map.of("codeowners", round(o), "contribution", round(c), "review", round(r)));
                ev.put("weights", Map.of("codeowners", W_CODEOWNERS, "contribution", W_CONTRIBUTION, "review", W_REVIEW));
                if (ca != null) {
                    Change latest = latestByPerson.get(personId);
                    ev.put("commits", (int) ca[1]);
                    ev.put("linesChanged", (int) ca[2]);
                    ev.put("lastCommitAt", latest.at().toString());
                    ev.put("lastCommitSha", latest.sha());
                }
                if (ra != null) {
                    ev.put("reviews", (int) ra[1]);
                }
                if (o > 0) {
                    ev.put("codeowners", Map.of("file", co.file(), "line", co.line(), "pattern", co.pattern()));
                }
                ev.put("halfLifeDays", halfLifeDays);
                ranked.add(new Candidate(personId, score, ev));
            }
            ranked.sort(Comparator.comparingDouble(Candidate::score).reversed().thenComparingLong(Candidate::personId));

            Set<Long> excluded = excludedMaintainers.getOrDefault(moduleId, Set.of());
            Long confirmed = confirmedMaintainer.get(moduleId);
            Long maintainer = null;
            if (confirmed == null) {
                maintainer = ranked.stream().filter(c -> !excluded.contains(c.personId()) && c.score() > 0)
                        .map(Candidate::personId).findFirst().orElse(null);
            }
            for (Candidate c : ranked) {
                if (Objects.equals(c.personId(), maintainer)) {
                    results.add(new Result(moduleId, c.personId(), OwnershipRole.MAINTAINER, c.score(), c.evidence()));
                } else if (c.score() >= MIN_CONTRIBUTOR_SCORE) {
                    results.add(new Result(moduleId, c.personId(), OwnershipRole.CONTRIBUTOR, c.score(), c.evidence()));
                }
            }
            if (co != null) {
                for (long personId : co.personIds()) {
                    results.add(new Result(moduleId, personId, OwnershipRole.CODEOWNER, 1.0,
                            Map.of("codeowners", Map.of("file", co.file(), "line", co.line(), "pattern", co.pattern()))));
                }
            }
            mc.stream().max(Comparator.comparing(Change::at)).ifPresent(latest ->
                    results.add(new Result(moduleId, latest.personId(), OwnershipRole.RECENT_MODIFIER, 1.0,
                            Map.of("lastCommitAt", latest.at().toString(), "lastCommitSha", latest.sha()))));
            review.entrySet().stream()
                    .max(Comparator.<Map.Entry<Long, double[]>>comparingDouble(e -> e.getValue()[0]).thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                    .ifPresent(e -> results.add(new Result(moduleId, e.getKey(), OwnershipRole.REVIEWER,
                            round(maxReview == 0 ? 0 : e.getValue()[0] / maxReview), Map.of("reviews", (int) e.getValue()[1]))));
        }
        return results;
    }

    double decay(Instant at) {
        double ageDays = Math.max(0, Duration.between(at, now).toHours() / 24.0);
        return Math.pow(0.5, ageDays / halfLifeDays);
    }

    private static double round(double v) {
        return Math.round(v * 10_000) / 10_000.0;
    }

    private static <T> Map<Long, List<T>> group(List<T> items, java.util.function.ToLongFunction<T> key) {
        Map<Long, List<T>> map = new HashMap<>();
        for (T item : items) {
            map.computeIfAbsent(key.applyAsLong(item), k -> new ArrayList<>()).add(item);
        }
        return map;
    }
}
