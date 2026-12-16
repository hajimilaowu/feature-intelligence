package io.featureintel.impact;

import io.featureintel.progress.RequirementChange;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** API views of changes and notifications. */
public final class Views {

    private Views() {
    }

    public record CiCheck(String name, CiState state, String url, Instant updatedAt) {
    }

    public record Ci(CiState state, List<CiCheck> checks) {
    }

    public record PersonRef(long id, String name, String email) {
    }

    public record ChangeView(long eventId, String kind, String status, String repository, String branch, String sha,
                             String title, String sourceBranch, PersonRef author, Instant committedAt, String featureKey,
                             String featureName, List<String> modules, int files, int linesAdded, int linesDeleted,
                             Ci ci, Long duplicateOfEventId, Long revertsEventId, Map<String, Integer> notifications) {
    }

    /**
     * @param change      the merged change it is about, or null
     * @param requirement the requirement change it is about, or null (exactly one of the two is set)
     */
    public record NotificationView(long id, NotificationStatus status, String note, PersonRef recipient,
                                   List<ImpactReason> reasons, ChangeView change, RequirementChange requirement,
                                   Instant createdAt, Instant updatedAt, long version) {
    }

    public record Transition(NotificationStatus from, NotificationStatus to, String actor, PersonRef actorPerson,
                             String note, Instant at) {
    }
}
