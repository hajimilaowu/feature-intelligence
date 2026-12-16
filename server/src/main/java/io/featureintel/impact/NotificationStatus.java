package io.featureintel.impact;

import java.util.Set;

public enum NotificationStatus {
    PENDING, IN_PROGRESS, RESOLVED, IGNORED;

    /** Allowed moves; a closed notification can be reopened. */
    boolean canMoveTo(NotificationStatus target) {
        return switch (this) {
            case PENDING -> Set.of(IN_PROGRESS, RESOLVED, IGNORED).contains(target);
            case IN_PROGRESS -> Set.of(PENDING, RESOLVED, IGNORED).contains(target);
            case RESOLVED, IGNORED -> target == PENDING;
        };
    }

    public boolean open() {
        return this == PENDING || this == IN_PROGRESS;
    }
}
