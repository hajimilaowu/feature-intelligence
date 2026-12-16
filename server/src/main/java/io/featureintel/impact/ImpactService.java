package io.featureintel.impact;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.Branch;
import io.featureintel.git.BranchKind;
import io.featureintel.git.GitQueries;
import io.featureintel.git.RepositoryScanned;
import io.featureintel.ownership.ModuleOwnership;
import io.featureintel.ownership.OwnershipRole;
import io.featureintel.ownership.OwnershipService;
import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Json;
import io.featureintel.shared.Sql;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Analyses changes that landed on integration branches and decides who needs to know.
 * <ul>
 *   <li>The owner of the changed feature</li>
 *   <li>Owners of features that depend on the changed feature</li>
 *   <li>Owners of other features linked to a changed module</li>
 *   <li>Maintainers of a changed module (when someone else changed it)</li>
 *   <li>People with unmerged work on a personal branch that changes the same modules</li>
 * </ul>
 * The author of the change is never notified about it. A change whose content was already analysed on this
 * repository (same fingerprint, not reverted) is recorded as a duplicate and notifies nobody again. A revert
 * closes the open notifications of the change it reverts and tells anyone who had already handled it.
 */
@Service
public class ImpactService {

    private static final Logger log = LoggerFactory.getLogger(ImpactService.class);
    private static final int MAX_FILES_IN_REASON = 5;

    record Change(long id, long projectId, long repositoryId, String branch, String sha, String mergedSha,
                  String sourceBranch, String featureKeyHint, Long authorPersonId, Instant committedAt, String title,
                  String fingerprint, String revertsSha) {
    }

    record ChangedFile(String path, Long moduleId, String modulePath, int linesAdded, int linesDeleted) {
    }

    private final JdbcClient jdbc;
    private final GitQueries git;
    private final FeatureService features;
    private final OwnershipService ownership;
    private final NotificationService notifications;

    ImpactService(JdbcClient jdbc, GitQueries git, FeatureService features, OwnershipService ownership,
                  NotificationService notifications) {
        this.jdbc = jdbc;
        this.git = git;
        this.features = features;
        this.ownership = ownership;
        this.notifications = notifications;
    }

    /** Runs after features and ownership were refreshed for the scanned repository. */
    @EventListener
    @Order(100)
    void on(RepositoryScanned event) {
        analysePending(event.repositoryId());
    }

    /** Analyses every change of the repository that has no impact event yet, oldest first. Idempotent. */
    @Transactional
    public int analysePending(long repositoryId) {
        List<Change> pending = jdbc.sql("""
                        select c.* from integration_change c left join impact_event e on e.change_id = c.id
                        where c.repository_id = ? and e.id is null order by c.id""")
                .param(repositoryId)
                .query((rs, i) -> new Change(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("repository_id"),
                        rs.getString("branch_name"), rs.getString("sha"), rs.getString("merged_sha"),
                        rs.getString("source_branch"), rs.getString("feature_key_hint"), Sql.nullableLong(rs, "author_person_id"),
                        Sql.instant(rs, "committed_at"), rs.getString("title"), rs.getString("fingerprint"),
                        rs.getString("reverts_sha")))
                .list();
        for (Change c : pending) {
            analyse(c);
        }
        return pending.size();
    }

    private void analyse(Change c) {
        List<ChangedFile> files = files(c.id());
        Feature feature = c.featureKeyHint() == null ? null : features.find(c.projectId(), c.featureKeyHint()).orElse(null);
        List<String> modulePaths = files.stream().map(ChangedFile::modulePath).filter(Objects::nonNull).distinct().sorted().toList();

        if (c.revertsSha() != null) {
            Optional<Long> original = eventForSha(c.repositoryId(), c.revertsSha());
            if (original.isPresent()) {
                handleRevert(c, feature, modulePaths, original.get());
                return;
            }
        }
        if (!files.isEmpty()) {
            Optional<Long> duplicateOf = activeEventWithFingerprint(c.repositoryId(), c.fingerprint(), c.id());
            if (duplicateOf.isPresent()) {
                insertEvent(c, feature, "DUPLICATE", modulePaths, duplicateOf.get(), null);
                return;
            }
        }
        long eventId = insertEvent(c, feature, "MERGE", modulePaths, null, null);
        Map<Long, List<ImpactReason>> byRecipient = recipients(c, feature, files);
        byRecipient.forEach((person, reasons) -> notifications.create(c.projectId(), eventId, person, reasons));
        log.info("Change {} on {}: {} recipient(s)", c.sha().substring(0, 7), c.branch(), byRecipient.size());
    }

    /**
     * The reverted change no longer applies: open notifications about it are closed by the system, and people who had
     * already handled it are told, because their follow-up work may need undoing too. Reverting a revert brings the
     * original change back, so that is analysed like a new change.
     */
    private void handleRevert(Change c, Feature feature, List<String> modulePaths, long originalEventId) {
        String originalKind = jdbc.sql("select kind from impact_event where id = ?").param(originalEventId).query(String.class).single();
        jdbc.sql("update impact_event set status = 'REVERTED' where id = ?").param(originalEventId).update();
        if (originalKind.equals("REVERT")) {
            long eventId = insertEvent(c, feature, "MERGE", modulePaths, null, originalEventId);
            recipients(c, feature, files(c.id())).forEach((person, reasons) -> notifications.create(c.projectId(), eventId, person, reasons));
            return;
        }
        long eventId = insertEvent(c, feature, "REVERT", modulePaths, null, originalEventId);
        String shortSha = c.sha().substring(0, 7);
        String originalTitle = jdbc.sql("""
                        select ic.title from impact_event e join integration_change ic on ic.id = e.change_id where e.id = ?""")
                .param(originalEventId).query(String.class).single();
        Long originalAuthor = jdbc.sql("""
                        select ic.author_person_id from impact_event e join integration_change ic on ic.id = e.change_id
                        where e.id = ?""")
                .param(originalEventId).query(Long.class).optional().orElse(null);
        for (NotificationService.Snapshot n : notifications.ofEvent(originalEventId)) {
            if (n.status().open()) {
                notifications.closeBySystem(n.id(), "原变更已被回滚（" + shortSha + "），不需要再处理");
            } else if (n.status() == NotificationStatus.RESOLVED && !Objects.equals(n.recipientPersonId(), c.authorPersonId())) {
                notifications.create(c.projectId(), eventId, n.recipientPersonId(), List.of(new ImpactReason(
                        "HANDLED_CHANGE_REVERTED", null, null, modulePaths, List.of(), null, null,
                        "你已经处理过的变更「" + originalTitle + "」被回滚了。如果你为它改过代码或配置，看看是否也需要撤回"
                                + (n.note() == null || n.note().isBlank() ? "" : "（你当时的处理说明：" + n.note() + "）"))));
            }
        }
        // The author never gets notifications about their own change, so nobody would tell them it was taken out.
        if (originalAuthor != null && !originalAuthor.equals(c.authorPersonId())) {
            String reverter = c.authorPersonId() == null ? "其他人" : jdbc.sql("select display_name from person where id = ?")
                    .param(c.authorPersonId()).query(String.class).optional().orElse("其他人");
            notifications.create(c.projectId(), eventId, originalAuthor, List.of(new ImpactReason(
                    "YOUR_CHANGE_REVERTED", feature == null ? null : feature.key(), feature == null ? null : feature.name(),
                    modulePaths, List.of(), null, null,
                    "你合入的「" + originalTitle + "」被 " + reverter + " 回滚了（" + shortSha + "）。"
                            + "看看回滚说明，需要的话修好后重新合入")));
        }
    }

    private Map<Long, List<ImpactReason>> recipients(Change c, Feature changed, List<ChangedFile> files) {
        Map<Long, List<ImpactReason>> result = new LinkedHashMap<>();
        // Files outside every module (README, root build files, CI config) say nothing about whose work is affected
        // when the repository has real modules; only a single-module repository's root is its code.
        boolean rootIsCode = git.modulesOfRepository(c.repositoryId()).stream().allMatch(m -> m.path().equals("."));
        List<ChangedFile> moduleFiles = files.stream()
                .filter(f -> f.moduleId() != null && (rootIsCode || !".".equals(f.modulePath()))).toList();
        Map<Long, List<ChangedFile>> filesByModule = moduleFiles.stream()
                .collect(Collectors.groupingBy(ChangedFile::moduleId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, String> modulePath = moduleFiles.stream()
                .collect(Collectors.toMap(ChangedFile::moduleId, ChangedFile::modulePath, (a, b) -> a));
        List<String> allModules = modulePath.values().stream().distinct().sorted().toList();

        // 0. The owner of the changed feature, when someone else changed it.
        if (changed != null && changed.ownerPersonId() != null && active(changed)) {
            add(result, changed.ownerPersonId(), new ImpactReason("OWNS_CHANGED_FEATURE", changed.key(), changed.name(),
                    allModules, sample(files), c.sourceBranch(), changed.ownerConfirmation() == null ? null : changed.ownerConfirmation().name(),
                    "你负责的 " + changed.key() + " " + changed.name() + " 有新的合入"));
        }

        // 1. Features that depend on the changed feature.
        if (changed != null) {
            FeatureDetail detail = features.detail(changed);
            for (FeatureDetail.DependencyLink d : detail.dependedBy()) {
                if (d.confirmation() == Confirmation.REJECTED) {
                    continue;
                }
                features.find(c.projectId(), d.featureKey()).filter(ImpactService::active).ifPresent(dep -> {
                    if (dep.ownerPersonId() != null) {
                        add(result, dep.ownerPersonId(), new ImpactReason("DEPENDS_ON_CHANGED_FEATURE", dep.key(), dep.name(),
                                allModules, sample(files), null, d.confirmation().name(),
                                dep.key() + " " + dep.name() + " 依赖 " + changed.key() + " " + changed.name()));
                    }
                });
            }
        }

        // 2. Other features linked to a changed module.
        if (!filesByModule.isEmpty()) {
            for (Feature f : features.list(c.projectId())) {
                if (!active(f) || f.ownerPersonId() == null || (changed != null && f.id() == changed.id())) {
                    continue;
                }
                for (FeatureDetail.ModuleLink m : features.detail(f).modules()) {
                    if (m.confirmation() != Confirmation.REJECTED && filesByModule.containsKey(m.moduleId())) {
                        add(result, f.ownerPersonId(), new ImpactReason("SHARES_MODULE", f.key(), f.name(),
                                List.of(modulePath.get(m.moduleId())), sample(filesByModule.get(m.moduleId())), null,
                                m.confirmation().name(), f.key() + " " + f.name() + " 也使用模块 " + modulePath.get(m.moduleId())));
                    }
                }
            }
        }

        // 3. Module maintainers.
        Map<Long, ModuleOwnership> maintainers = new HashMap<>();
        ownership.forModules(filesByModule.keySet()).stream()
                .filter(o -> o.role() == OwnershipRole.MAINTAINER && o.confirmation() != Confirmation.REJECTED)
                .sorted(Comparator.comparing((ModuleOwnership o) -> o.confirmation() != Confirmation.CONFIRMED)
                        .thenComparing(o -> -o.score()))
                .forEach(o -> maintainers.putIfAbsent(o.moduleId(), o));
        maintainers.forEach((moduleId, o) -> add(result, o.personId(), new ImpactReason("MODULE_MAINTAINER", null, null,
                List.of(modulePath.get(moduleId)), sample(filesByModule.get(moduleId)), null, o.confirmation().name(),
                "你是模块 " + modulePath.get(moduleId) + " 的" + (o.confirmation() == Confirmation.CONFIRMED ? "维护人" : "推断维护人"))));

        // 4. Unmerged personal work on the same modules.
        Map<Long, Branch> branches = git.branchesOfRepository(c.repositoryId()).stream()
                .filter(b -> b.kind() == BranchKind.FEATURE && !b.deleted() && !b.name().equals(c.sourceBranch()))
                .collect(Collectors.toMap(Branch::id, b -> b));
        Map<String, Set<Long>> overlap = new LinkedHashMap<>();
        Map<String, Branch> overlapBranch = new HashMap<>();
        for (GitQueries.ExclusiveChange e : git.exclusiveChanges(c.repositoryId())) {
            Branch b = branches.get(e.branchId());
            if (b == null || e.personId() == null || e.moduleId() == null || !filesByModule.containsKey(e.moduleId())) {
                continue;
            }
            String key = e.personId() + "|" + b.id();
            overlap.computeIfAbsent(key, k -> new TreeSet<>()).add(e.moduleId());
            overlapBranch.put(key, b);
        }
        overlap.forEach((key, moduleIds) -> {
            long person = Long.parseLong(key.substring(0, key.indexOf('|')));
            Branch b = overlapBranch.get(key);
            List<String> mods = moduleIds.stream().map(modulePath::get).sorted().toList();
            List<ChangedFile> overlapping = moduleIds.stream().flatMap(id -> filesByModule.get(id).stream()).toList();
            add(result, person, new ImpactReason("BRANCH_OVERLAP", b.featureKey(), null, mods, sample(overlapping), b.name(),
                    null, "你的分支 " + b.name() + " 还没合入，也改了 " + String.join("、", mods) + "，合入前建议先同步 " + c.branch()));
        });

        if (c.authorPersonId() != null) {
            result.remove(c.authorPersonId());
        }
        return result;
    }

    private static boolean active(Feature f) {
        return f.status() != FeatureStatus.DONE && f.status() != FeatureStatus.ARCHIVED;
    }

    private static void add(Map<Long, List<ImpactReason>> result, long person, ImpactReason reason) {
        List<ImpactReason> list = result.computeIfAbsent(person, p -> new ArrayList<>());
        if (!list.contains(reason)) {
            list.add(reason);
        }
    }

    private static List<String> sample(List<ChangedFile> files) {
        return files.stream().map(ChangedFile::path).distinct().limit(MAX_FILES_IN_REASON).toList();
    }

    List<ChangedFile> files(long changeId) {
        return jdbc.sql("""
                        select f.path, f.module_id, m.path as module_path, f.lines_added, f.lines_deleted
                        from integration_change_file f left join code_module m on m.id = f.module_id
                        where f.change_id = ? order by f.path""")
                .param(changeId)
                .query((rs, i) -> new ChangedFile(rs.getString("path"), Sql.nullableLong(rs, "module_id"),
                        rs.getString("module_path"), rs.getInt("lines_added"), rs.getInt("lines_deleted")))
                .list();
    }

    /** Reverts name the reverted commit by full or abbreviated sha. */
    private Optional<Long> eventForSha(long repositoryId, String sha) {
        return jdbc.sql("""
                        select e.id from impact_event e join integration_change c on c.id = e.change_id
                        where c.repository_id = ? and (c.sha like ? or c.merged_sha like ?) and e.kind <> 'DUPLICATE'
                        order by e.id desc limit 1""")
                .params(repositoryId, sha + "%", sha + "%")
                .query(Long.class).optional();
    }

    private Optional<Long> activeEventWithFingerprint(long repositoryId, String fingerprint, long excludeChangeId) {
        return jdbc.sql("""
                        select e.id from impact_event e join integration_change c on c.id = e.change_id
                        where c.repository_id = ? and c.fingerprint = ? and c.id <> ? and e.kind = 'MERGE' and e.status = 'ACTIVE'
                        order by e.id limit 1""")
                .params(repositoryId, fingerprint, excludeChangeId)
                .query(Long.class).optional();
    }

    private long insertEvent(Change c, Feature feature, String kind, List<String> modules, Long duplicateOf, Long reverts) {
        return jdbc.sql("""
                        insert into impact_event(project_id, change_id, feature_id, kind, duplicate_of_id, reverts_event_id, modules)
                        values (?, ?, ?, ?, ?, ?, cast(? as jsonb)) returning id""")
                .params(c.projectId(), c.id(), feature == null ? null : feature.id(), kind, duplicateOf, reverts, Json.write(modules))
                .query(Long.class).single();
    }
}
