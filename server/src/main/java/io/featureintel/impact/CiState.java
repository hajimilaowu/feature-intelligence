package io.featureintel.impact;

import java.util.Collection;
import java.util.Locale;

public enum CiState {
    PENDING, SUCCESS, FAILURE, UNKNOWN;

    /** Accepts the words GitHub, GitLab and Jenkins use. */
    static CiState parse(String value) {
        if (value == null) {
            return UNKNOWN;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "success", "succeeded", "passed", "pass", "ok", "green" -> SUCCESS;
            case "failure", "failed", "fail", "error", "errored", "red", "timed_out", "cancelled", "canceled",
                 "action_required" -> FAILURE;
            case "pending", "queued", "in_progress", "running", "created", "waiting", "requested" -> PENDING;
            default -> UNKNOWN;
        };
    }

    static CiState overall(Collection<CiState> states) {
        if (states.isEmpty()) {
            return UNKNOWN;
        }
        if (states.contains(FAILURE)) {
            return FAILURE;
        }
        if (states.contains(PENDING) || states.contains(UNKNOWN)) {
            return PENDING;
        }
        return SUCCESS;
    }
}
