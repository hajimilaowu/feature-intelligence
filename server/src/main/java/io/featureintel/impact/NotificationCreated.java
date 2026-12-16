package io.featureintel.impact;

/**
 * Published when a person gets a new notification, inside the transaction that created it. Listeners that reach
 * outside the server (chat bots) must wait for the commit.
 */
public record NotificationCreated(long notificationId, long projectId, long recipientPersonId) {
}
