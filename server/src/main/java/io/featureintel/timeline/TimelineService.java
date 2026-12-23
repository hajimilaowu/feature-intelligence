package io.featureintel.timeline;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.progress.ProgressEntry;
import io.featureintel.progress.ProgressService;
import io.featureintel.progress.RequirementChange;
import io.featureintel.progress.RequirementService;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/** Builds a feature's timeline and derives its stage, so nobody has to ask "how far is it?". */
@Service
public class TimelineService {

    private static final int MAX_COMMITS = 40;

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final FeatureService features;
    private final ProgressService progress;
    private final RequirementService requirements;

    /** Features in development with no activity for this long are flagged on the overview. */
    static final int STALE_DAYS = 7;
    private static final List<String> STAGE_ORDER = List.of("NOT_STARTED", "IN_DEVELOPMENT", "PARTLY_INTEGRATED",
            "INTEGRATED", "RELEASED", "DONE", "ARCHIVED");

    private final PersonService people;
    private final Clock clock;

    TimelineService(JdbcClient jdbc, ProjectService projects, FeatureService features, ProgressService progress,
                    RequirementService requirements, PersonService people, Optional<Clock> clock) {
        this.people = people;
        this.clock = clock.orElse(Clock.systemUTC());
        this.jdbc = jdbc;
        this.projects = projects;
        this.features = features;
        this.progress = progress;
        this.requirements = requirements;
    }

    @Transactional(readOnly = true)
    public Timeline timeline(String projectKey, String featureKey) {
        Project project = projects.getByKey(projectKey);
        Feature feature = features.get(project.id(), featureKey);
        FeatureDetail detail = features.detail(feature);
        List<String> branchNames = detail.branches().stream().map(FeatureDetail.BranchLink::branchName).distinct().toList();

        List<Timeline.Event> events = new ArrayList<>();
        List<Merge> merges = merges(project.id(), feature.key(), branchNames);
        merges.forEach(m -> events.add(new Timeline.Event(m.at(), "MERGE",
                "合入 " + m.repository() + ":" + m.branch() + "：" + m.title(),
                (m.sourceBranch() == null ? "" : "来自 " + m.sourceBranch() + "，") + m.sha().substring(0, Math.min(7, m.sha().length()))
                        + (m.releasedBranch() == null ? "" : "，已发布到 " + m.releasedBranch()),
                m.author(), m.status(), m.sha())));
        commits(project.id(), feature.key(), detail).forEach(events::add);
        List<ProgressEntry> notes = progress.ofFeature(feature.id(), 100);
        notes.forEach(p -> events.add(new Timeline.Event(p.createdAt(), "PROGRESS", p.summary(), progressDetail(p),
                p.personName(), p.blockers() == null ? null : "BLOCKED", String.valueOf(p.id()))));
        requirements.ofFeature(feature.id(), 100).forEach(c -> events.add(new Timeline.Event(c.createdAt(), "REQUIREMENT",
                c.summary(), requirementDetail(c), c.recordedByName(), c.status(), String.valueOf(c.id()))));
        List<Impact> impacts = impacts(project.id(), feature.key());
        impacts.forEach(i -> events.add(new Timeline.Event(i.at(), "IMPACT", i.title(), "发给 " + i.recipient(),
                i.recipient(), i.status(), String.valueOf(i.notificationId()))));
        events.sort(Comparator.comparing(Timeline.Event::at, Comparator.nullsLast(Comparator.reverseOrder())));

        int openImpacts = (int) impacts.stream().filter(i -> i.status().equals("PENDING") || i.status().equals("IN_PROGRESS")).count();
        return new Timeline(feature.key(), feature.name(), stage(feature, detail, merges, notes, openImpacts,
                events.isEmpty() ? null : events.getFirst().at()), events);
    }

    /** Stage of every feature in a project, for the feature map and "my features". */
    @Transactional(readOnly = true)
    public Map<String, Timeline.Stage> stages(String projectKey) {
        Project project = projects.getByKey(projectKey);
        Map<String, Timeline.Stage> result = new LinkedHashMap<>();
        for (Feature f : features.list(project.id())) {
            FeatureDetail detail = features.detail(f);
            List<String> branchNames = detail.branches().stream().map(FeatureDetail.BranchLink::branchName).distinct().toList();
            List<ProgressEntry> notes = progress.ofFeature(f.id(), 1);
            List<Merge> merges = merges(project.id(), f.key(), branchNames);
            int open = (int) impacts(project.id(), f.key()).stream()
                    .filter(i -> i.status().equals("PENDING") || i.status().equals("IN_PROGRESS")).count();
            Instant last = Stream.of(notes.stream().map(ProgressEntry::createdAt),
                            merges.stream().map(Merge::at),
                            detail.branches().stream().map(FeatureDetail.BranchLink::lastCommitAt))
                    .flatMap(s -> s).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            result.put(f.key(), stage(f, detail, merges, notes, open, last));
        }
        return result;
    }

    /** Every feature with its stage, latest note, requirement changes in force and what needs attention first. */
    @Transactional(readOnly = true)
    public ProjectOverview overview(String projectKey) {
        Project project = projects.getByKey(projectKey);
        Map<Long, Person> persons = people.byId(project.id());
        Map<String, Timeline.Stage> stages = stages(projectKey);
        Instant staleBefore = clock.instant().minus(Duration.ofDays(STALE_DAYS));
        List<ProjectOverview.Row> rows = new ArrayList<>();
        for (Feature f : features.list(project.id())) {
            Timeline.Stage stage = stages.get(f.key());
            ProjectOverview.LatestProgress latest = progress.ofFeature(f.id(), 1).stream().findFirst()
                    .map(p -> new ProjectOverview.LatestProgress(p.summary(), p.nextSteps(), p.personName(), p.createdAt()))
                    .orElse(null);
            List<RequirementChange> active = requirements.ofFeature(f.id(), 100).stream()
                    .filter(c -> c.status().equals("ACTIVE")).toList();
            ProjectOverview.LatestRequirement latestReq = active.stream().findFirst()
                    .map(c -> new ProjectOverview.LatestRequirement(c.summary(), c.recordedByName(), c.createdAt())).orElse(null);
            List<String> attention = new ArrayList<>();
            if (stage.blockers() != null && !stage.blockers().isBlank()) {
                attention.add("有卡点：" + stage.blockers());
            }
            boolean working = stage.code().equals("IN_DEVELOPMENT") || stage.code().equals("PARTLY_INTEGRATED");
            if (working && stage.lastActivityAt() != null && stage.lastActivityAt().isBefore(staleBefore)) {
                attention.add(Duration.between(stage.lastActivityAt(), clock.instant()).toDays() + " 天没有动静");
            }
            if (stage.openImpacts() > 0) {
                attention.add(stage.openImpacts() + " 条影响待处理");
            }
            if (f.ownerPersonId() == null && !stage.code().equals("DONE") && !stage.code().equals("ARCHIVED")) {
                attention.add("没有负责人");
            }
            Person owner = f.ownerPersonId() == null ? null : persons.get(f.ownerPersonId());
            rows.add(new ProjectOverview.Row(f.key(), f.name(), f.domainName(), owner == null ? null : owner.displayName(),
                    stage, latest, active.size(), latestReq, attention));
        }
        // Things that need someone first, then by stage, then most recently active.
        rows.sort(Comparator.comparing((ProjectOverview.Row r) -> r.attention().isEmpty())
                .thenComparing(r -> STAGE_ORDER.indexOf(r.stage().code()))
                .thenComparing(r -> r.stage().lastActivityAt(), Comparator.nullsLast(Comparator.reverseOrder())));
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String code : STAGE_ORDER) {
            int n = (int) rows.stream().filter(r -> r.stage().code().equals(code)).count();
            if (n > 0) {
                counts.put(code, n);
            }
        }
        return new ProjectOverview(counts, STALE_DAYS, rows);
    }

    private static Timeline.Stage stage(Feature f, FeatureDetail detail, List<Merge> merges, List<ProgressEntry> notes, int openImpacts,
                                Instant lastActivity) {
        String blockers = notes.isEmpty() ? null : notes.getFirst().blockers();
        if (f.status() == FeatureStatus.DONE) {
            return new Timeline.Stage("DONE", "已完成", "负责人已标记完成", null, openImpacts, lastActivity);
        }
        if (f.status() == FeatureStatus.ARCHIVED) {
            return new Timeline.Stage("ARCHIVED", "已归档", null, null, openImpacts, lastActivity);
        }
        List<FeatureDetail.BranchLink> live = detail.branches().stream().filter(b -> !b.deleted()).toList();
        int unmerged = live.stream().mapToInt(FeatureDetail.BranchLink::exclusiveCommits).sum();
        long branchesWithWork = live.stream().filter(b -> b.exclusiveCommits() > 0).count();
        List<Merge> active = merges.stream().filter(m -> !"REVERTED".equals(m.status()) && !"REVERT".equals(m.status())).toList();
        if (!active.isEmpty() && unmerged == 0 && active.stream().allMatch(m -> m.releasedBranch() != null)) {
            String where = active.stream().map(Merge::releasedBranch).distinct().sorted().reduce((a, b) -> a + "、" + b).orElse("");
            return new Timeline.Stage("RELEASED", "已发布", "合入的改动都已进入 " + where, blockers, openImpacts, lastActivity);
        }
        if (!active.isEmpty() && unmerged == 0) {
            return new Timeline.Stage("INTEGRATED", "已合入集成分支", active.size() + " 次合入，分支上没有未合入的提交",
                    blockers, openImpacts, lastActivity);
        }
        if (!active.isEmpty()) {
            return new Timeline.Stage("PARTLY_INTEGRATED", "部分合入", "已合入 " + active.size() + " 次，"
                    + branchesWithWork + " 个分支还有 " + unmerged + " 个提交未合入", blockers, openImpacts, lastActivity);
        }
        if (!merges.isEmpty() && unmerged == 0) {
            return new Timeline.Stage("IN_DEVELOPMENT", "开发中", "合入过的改动已全部回滚，修好后需要重新合入", blockers,
                    openImpacts, lastActivity);
        }
        if (unmerged > 0 || !notes.isEmpty()) {
            String d = unmerged > 0 ? branchesWithWork + " 个分支上有 " + unmerged + " 个提交还没合入" : "有开发进度记录，代码还没提交";
            return new Timeline.Stage("IN_DEVELOPMENT", "开发中", d, blockers, openImpacts, lastActivity);
        }
        return new Timeline.Stage("NOT_STARTED", "未开始", live.isEmpty() ? "还没有分支" : "分支上还没有提交", null,
                openImpacts, lastActivity);
    }

    private record Merge(Instant at, String repository, String branch, String sha, String title, String sourceBranch,
                         String author, String status, String releasedBranch) {
    }

    private List<Merge> merges(long projectId, String featureKey, List<String> branchNames) {
        return jdbc.sql("""
                        select ic.committed_at, r.name as repo_name, ic.branch_name, ic.sha, ic.title, ic.source_branch,
                               coalesce(p.display_name, ic.author_name) as author,
                               case when e.status = 'REVERTED' then 'REVERTED' else e.kind end as status,
                               ic.released_branch
                        from integration_change ic
                        join code_repository r on r.id = ic.repository_id
                        left join impact_event e on e.change_id = ic.id
                        left join person p on p.id = ic.author_person_id
                        where ic.project_id = :project
                          and (ic.feature_key_hint = :key or ic.source_branch in (:branches))
                          and coalesce(e.kind, 'MERGE') <> 'DUPLICATE'
                        order by ic.committed_at desc""")
                .param("project", projectId).param("key", featureKey)
                .param("branches", branchNames.isEmpty() ? List.of("") : branchNames)
                .query((rs, i) -> new Merge(Sql.instant(rs, "committed_at"), rs.getString("repo_name"),
                        rs.getString("branch_name"), rs.getString("sha"), rs.getString("title"), rs.getString("source_branch"),
                        rs.getString("author"), rs.getString("status"), rs.getString("released_branch")))
                .list();
    }

    /** Commits that name the feature in their message, and unmerged commits on its branches. */
    private List<Timeline.Event> commits(long projectId, String featureKey, FeatureDetail detail) {
        List<Long> branchIds = detail.branches().stream().map(FeatureDetail.BranchLink::branchId).toList();
        return jdbc.sql("""
                        select distinct c.sha, c.committed_at, c.message, coalesce(p.display_name, c.author_name) as author,
                               r.name as repo_name, c.lines_added, c.lines_deleted
                        from git_commit c
                        join code_repository r on r.id = c.repository_id
                        left join person p on p.id = c.author_person_id
                        where r.project_id = :project and c.parent_count <= 1
                          and (c.message ~* :pattern
                               or c.id in (select commit_id from branch_exclusive_commit where branch_id in (:branches)))
                        order by c.committed_at desc
                        limit :limit""")
                .param("project", projectId)
                // Keys are letters, digits and one dash (FeatureService.KEY), so they need no escaping.
                .param("pattern", "(^|[^A-Za-z0-9])" + featureKey + "([^0-9]|$)")
                .param("branches", branchIds.isEmpty() ? List.of(-1L) : branchIds)
                .param("limit", MAX_COMMITS)
                .query((rs, i) -> {
                    String message = Objects.requireNonNullElse(rs.getString("message"), "").strip();
                    String title = message.lines().findFirst().orElse("");
                    return new Timeline.Event(Sql.instant(rs, "committed_at"), "COMMIT", title,
                            rs.getString("repo_name") + " · " + rs.getString("sha").substring(0, 7) + " · +"
                                    + rs.getInt("lines_added") + " −" + rs.getInt("lines_deleted"),
                            rs.getString("author"), null, rs.getString("sha"));
                })
                .list();
    }

    private record Impact(long notificationId, Instant at, String title, String recipient, String status) {
    }

    /** Notifications whose reasons name this feature: upstream changes that affected it, and how they were handled. */
    private List<Impact> impacts(long projectId, String featureKey) {
        return jdbc.sql("""
                        select n.id, n.created_at, n.status, p.display_name,
                               coalesce(ic.title, '需求变更：' || rc.summary) as title
                        from notification n
                        join person p on p.id = n.recipient_person_id
                        left join impact_event e on e.id = n.impact_event_id
                        left join integration_change ic on ic.id = e.change_id
                        left join requirement_change rc on rc.id = n.requirement_change_id
                        where n.project_id = :project
                          and n.reasons @> cast(:match as jsonb)
                        order by n.created_at desc""")
                .param("project", projectId)
                .param("match", "[{\"featureKey\":" + io.featureintel.shared.Json.write(featureKey) + "}]")
                .query((rs, i) -> new Impact(rs.getLong("id"), Sql.instant(rs, "created_at"),
                        "上游变更影响到这里：" + rs.getString("title"), rs.getString("display_name"), rs.getString("status")))
                .list();
    }

    private static String progressDetail(ProgressEntry p) {
        List<String> parts = new ArrayList<>();
        if (p.nextSteps() != null) {
            parts.add("下一步：" + p.nextSteps());
        }
        if (p.blockers() != null) {
            parts.add("卡点：" + p.blockers());
        }
        if (p.decisions() != null) {
            parts.add("决定：" + p.decisions());
        }
        return parts.isEmpty() ? null : String.join("；", parts);
    }

    private static String requirementDetail(RequirementChange c) {
        List<String> parts = new ArrayList<>();
        if (c.reason() != null) {
            parts.add("原因：" + c.reason());
        }
        if (c.requestedBy() != null) {
            parts.add("提出：" + c.requestedBy());
        }
        if (c.requirementVersion() != null) {
            parts.add("需求版本 " + c.requirementVersion());
        }
        if (c.retractNote() != null) {
            parts.add("已撤回：" + c.retractNote());
        }
        return parts.isEmpty() ? null : String.join("；", parts);
    }
}
