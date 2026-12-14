/**
 * Change impact and notifications: what landed on an integration branch, who it affects and why, CI results,
 * reverts, and the notification lifecycle (pending, in progress, resolved, ignored with a reason).
 * <p>
 * Branch-aware by design: only changes on a repository's integration branches are analysed. Work on personal
 * branches never notifies anyone; personal branches only appear as recipients ("develop changed a module your
 * branch also changes").
 */
package io.featureintel.impact;
