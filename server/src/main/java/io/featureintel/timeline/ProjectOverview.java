package io.featureintel.timeline;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Where every feature of a project stands, for a lead or tester who wants the whole picture without asking around:
 * the derived stage, the latest progress note, requirement changes still in force, and what needs attention.
 *
 * @param stageCounts number of features per stage code, in stage order
 * @param staleDays   a feature in development with no activity for this many days is flagged
 */
public record ProjectOverview(Map<String, Integer> stageCounts, int staleDays, List<Row> features) {

    /**
     * @param attention short reasons someone should look at it ("有卡点：…", "7 天没有动静", "2 条影响待处理"), empty when none
     */
    public record Row(String key, String name, String domainName, String ownerName, Timeline.Stage stage,
                      LatestProgress latestProgress, int activeRequirementChanges, LatestRequirement latestRequirement,
                      List<String> attention) {
    }

    public record LatestProgress(String summary, String nextSteps, String personName, Instant at) {
    }

    public record LatestRequirement(String summary, String recordedByName, Instant at) {
    }
}
