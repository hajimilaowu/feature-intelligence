package io.featureintel.impact;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.progress.RequirementChange;
import io.featureintel.progress.RequirementChanged;
import io.featureintel.progress.RequirementService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * A requirement change matters to the owners of features that depend on the changed feature, and to its own owner when
 * someone else recorded it. They get a notification in the same life cycle as merged changes. The person who recorded
 * it is never notified.
 */
@Service
class RequirementImpactService {

    private final FeatureService features;
    private final RequirementService requirements;
    private final NotificationService notifications;

    RequirementImpactService(FeatureService features, RequirementService requirements, NotificationService notifications) {
        this.features = features;
        this.requirements = requirements;
        this.notifications = notifications;
    }

    @EventListener
    void on(RequirementChanged event) {
        RequirementChange change = requirements.get(event.requirementChangeId());
        Feature changed = features.find(event.projectId(), change.featureKey()).orElseThrow();
        FeatureDetail detail = features.detail(changed);
        String detailText = "「" + ImpactText.oneLine(change.summary()) + "」"
                + (change.reason() == null ? "" : "，原因：" + ImpactText.oneLine(change.reason()))
                + (change.requestedBy() == null ? "" : "，提出人：" + change.requestedBy());

        Map<Long, List<ImpactReason>> byRecipient = new LinkedHashMap<>();
        if (changed.ownerPersonId() != null) {
            byRecipient.computeIfAbsent(changed.ownerPersonId(), k -> new ArrayList<>()).add(new ImpactReason(
                    "OWNS_FEATURE_REQUIREMENT_CHANGED", changed.key(), changed.name(), List.of(), List.of(), null,
                    changed.ownerConfirmation() == null ? null : changed.ownerConfirmation().name(),
                    "你负责的 " + changed.key() + " 需求变了：" + detailText));
        }
        for (FeatureDetail.DependencyLink d : detail.dependedBy()) {
            if (d.confirmation().name().equals("REJECTED")) {
                continue;
            }
            features.find(event.projectId(), d.featureKey()).filter(f -> f.ownerPersonId() != null).ifPresent(f ->
                    byRecipient.computeIfAbsent(f.ownerPersonId(), k -> new ArrayList<>()).add(new ImpactReason(
                            "DEPENDS_ON_CHANGED_REQUIREMENT", f.key(), f.name(), List.of(), List.of(), null,
                            d.confirmation().name(),
                            "你的 " + f.key() + " 依赖 " + changed.key() + "，它的需求变了：" + detailText
                                    + "。看看接口、数据或业务规则是否要跟着改")));
        }
        byRecipient.remove(event.recordedByPersonId());
        byRecipient.forEach((person, reasons) ->
                notifications.createForRequirement(event.projectId(), change.id(), person, reasons));
    }
}
