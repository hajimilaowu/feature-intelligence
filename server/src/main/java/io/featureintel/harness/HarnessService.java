package io.featureintel.harness;

import io.featureintel.feature.BranchContext;
import io.featureintel.feature.BranchContextService;
import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureDetail;
import io.featureintel.feature.FeatureService;
import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.ModuleDetector;
import io.featureintel.ownership.ModuleOwnership;
import io.featureintel.ownership.OwnershipRole;
import io.featureintel.ownership.OwnershipService;
import io.featureintel.people.Person;
import io.featureintel.people.PersonService;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.Confirmation;
import io.featureintel.shared.Sql;
import io.featureintel.git.RepositoryScanned;
import io.featureintel.impact.ImpactText;
import io.featureintel.impact.NotificationService;
import io.featureintel.impact.NotificationStatus;
import io.featureintel.impact.Views;
import io.featureintel.progress.ProgressEntry;
import io.featureintel.progress.ProgressService;
import io.featureintel.progress.RequirementChange;
import io.featureintel.progress.RequirementService;
import io.featureintel.shared.NotFoundException;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Turns hook events from AI coding tools into sessions, development events and injected feature context. */
@Service
public class HarnessService {

    static final Set<String> EVENTS = Set.of("SessionStart", "PostToolUse", "Stop", "SessionEnd");
    private static final int MAX_FILES_PER_EVENT = 50;
    private static final int CONTEXT_IMPACTS = 5;
    private static final int CONTEXT_PROGRESS = 3;
    private static final int CONTEXT_REQUIREMENTS = 3;
    private static final int MAX_LISTED_IMPACTS = 20;

    private final JdbcClient jdbc;
    private final GitQueries git;
    private final ProjectService projects;
    private final BranchContextService contexts;
    private final FeatureService features;
    private final OwnershipService ownership;
    private final PersonService people;
    private final NotificationService notifications;
    private final ProgressService progress;
    private final RequirementService requirements;

    HarnessService(JdbcClient jdbc, GitQueries git, ProjectService projects, BranchContextService contexts,
                   FeatureService features, OwnershipService ownership, PersonService people,
                   NotificationService notifications, ProgressService progress, RequirementService requirements) {
        this.notifications = notifications;
        this.progress = progress;
        this.requirements = requirements;
        this.jdbc = jdbc;
        this.git = git;
        this.projects = projects;
        this.contexts = contexts;
        this.features = features;
        this.ownership = ownership;
        this.people = people;
    }

    private record Resolved(Project project, CodeRepository repo, String branch, BranchContext ctx) {
    }

    @Transactional
    public HookResponse handle(HookRequest req) {
        validate(req);
        if (!EVENTS.contains(req.event())) {
            throw new BadRequestException("Unsupported event: " + req.event());
        }
        Object resolved = resolve(req);
        if (resolved instanceof HookResponse unknown) {
            return unknown;
        }
        Resolved r = (Resolved) resolved;
        BranchContext ctx = r.ctx();
        Long featureId = ctx.feature() == null ? null : ctx.feature().feature().id();
        Long personId = Optional.ofNullable(req.userEmail())
                .flatMap(email -> people.resolveOwnerReference(r.project().id(), email))
                .map(Person::id).orElse(null);

        long sessionId = upsertSession(req, r.project().id(), r.repo().id(), featureId, personId, r.branch(), ctx.stage().name());
        String context = null;
        switch (req.event()) {
            case "SessionStart" -> {
                if (req.chatHandle() != null && !req.chatHandle().isBlank() && req.userEmail() != null) {
                    people.setChatHandleByEmail(req.userEmail(), req.chatHandle());
                }
                context = render(r, personId);
                jdbc.sql("update harness_session set context_chars = ? where id = ?").params(context.length(), sessionId).update();
                recordEvent(sessionId, "SESSION_START", null, null, null);
            }
            case "PostToolUse" -> recordEdits(sessionId, r.repo(), req);
            case "SessionEnd" -> recordEvent(sessionId, "SESSION_END", null, null, null);
            default -> {
                // Stop: only last_event_at moves; the assistant's reply is never stored.
            }
        }
        return new HookResponse(true, sessionId, r.project().key(), r.repo().name(), r.branch(), ctx.featureKey(),
                ctx.stage().name(), context, null);
    }

    /** What a session started now would receive, without recording anything (for `fi-hook.py context`). */
    @Transactional(readOnly = true)
    public HookResponse preview(HookRequest req) {
        if (req == null || req.repository() == null || blank(req.repository().root())) {
            throw new BadRequestException("repository.root is required");
        }
        Object resolved = resolve(req);
        if (resolved instanceof HookResponse unknown) {
            return unknown;
        }
        Resolved r = (Resolved) resolved;
        Long personId = people.byEmail(r.project().id(), req.userEmail()).map(Person::id).orElse(null);
        return new HookResponse(true, null, r.project().key(), r.repo().name(), r.branch(), r.ctx().featureKey(),
                r.ctx().stage().name(), render(r, personId), null);
    }

    /**
     * The project a question from an AI tool or the command line is about: the one named, or the one the developer's
     * current repository belongs to.
     */
    @Transactional(readOnly = true)
    public String projectFor(String projectKey, HookRequest.Repo repository) {
        if (projectKey != null && !projectKey.isBlank()) {
            return projects.getByKey(projectKey.trim()).key();
        }
        if (repository == null || blank(repository.root())) {
            List<Project> all = projects.list();
            if (all.size() == 1) {
                return all.getFirst().key();
            }
            throw new BadRequestException("有多个项目，请在仓库目录里运行，或者用 --project 指定项目");
        }
        Object resolved = resolve(new HookRequest("cli", "Lookup", "lookup", null, repository, null, null, null, null, null, null));
        if (resolved instanceof HookResponse unknown) {
            // Asked from a folder that is not a registered repository: with a single project there is no doubt.
            List<Project> all = projects.list();
            if (all.size() == 1) {
                return all.getFirst().key();
            }
            throw new BadRequestException(unknown.message());
        }
        return ((Resolved) resolved).project().key();
    }

    private Object resolve(HookRequest req) {
        List<CodeRepository> candidates = RepositoryLocator.locate(git.allRepositories(), req.repository());
        if (req.project() != null && !req.project().isBlank()) {
            long projectId = projects.getByKey(req.project()).id();
            candidates = candidates.stream().filter(c -> c.projectId() == projectId).toList();
        }
        if (candidates.isEmpty()) {
            return HookResponse.unknown("This repository is not registered in Feature Intelligence");
        }
        if (candidates.size() > 1) {
            return HookResponse.unknown("This repository is registered in several projects; set the project in the hook config");
        }
        CodeRepository repo = candidates.getFirst();
        Project project = projects.getById(repo.projectId());
        String branch = Optional.ofNullable(req.repository().branch()).filter(b -> !b.isBlank()).orElse("HEAD");
        return new Resolved(project, repo, branch, contexts.resolve(project.key(), repo.name(), branch));
    }

    private String render(Resolved r, Long personId) {
        String impacts = personId == null ? "" : impactSection(r.project().id(), personId);
        FeatureDetail detail = r.ctx().feature();
        ContextRenderer.History history = detail == null ? ContextRenderer.History.EMPTY
                : new ContextRenderer.History(progress.ofFeature(detail.feature().id(), CONTEXT_PROGRESS),
                requirements.ofFeature(detail.feature().id(), CONTEXT_REQUIREMENTS).stream()
                        .filter(c -> c.status().equals("ACTIVE")).toList());
        return ContextRenderer.render(r.ctx(), r.repo().integrationBranches(), lookups(r.project().id(), detail),
                history, impacts);
    }

    /** Where a note from an AI tool belongs: the developer's clone, branch, feature and person. */
    public record NoteRequest(String project, HookRequest.Repo repository, String userEmail, String tool, String featureKey,
                              String summary, String nextSteps, String blockers, String decisions, String reason,
                              String requestedBy, String requirementVersion) {

        public NoteRequest withUserEmail(String email) {
            return new NoteRequest(project, repository, email, tool, featureKey, summary, nextSteps, blockers, decisions,
                    reason, requestedBy, requirementVersion);
        }
    }

    public record NoteAnswer(String project, String featureKey, String text, Long id) {
    }

    /**
     * The AI tool writes down what was done, what comes next, blockers and decisions, so the next session (in any AI
     * tool) and the people who depend on this feature see where it stands without asking.
     */
    @Transactional
    public NoteAnswer recordProgress(NoteRequest req) {
        Resolved r = resolveForNote(req);
        Long personId = people.byEmail(r.project().id(), req.userEmail()).map(Person::id).orElse(null);
        Long featureId = r.ctx().feature() == null ? null : r.ctx().feature().feature().id();
        String email = blank(req.userEmail()) ? null : trim(req.userEmail().trim().toLowerCase(Locale.ROOT), 320);
        ProgressEntry e = progress.record(new ProgressService.Origin(r.project().id(), featureId, personId, r.repo().id(),
                        r.branch(), email, trim(req.tool(), 40)),
                new ProgressService.NewEntry(req.summary(), req.nextSteps(), req.blockers(), req.decisions()));
        String where = e.featureKey() != null ? e.featureKey() + " " + e.featureName()
                : "分支 " + r.branch() + "（还没关联 Feature，推送并扫描后会自动补上）";
        return new NoteAnswer(r.project().key(), e.featureKey(), "已记录进度 #" + e.id() + "：" + where, e.id());
    }

    /**
     * A requirement change the developer confirmed in their AI tool. It goes on the feature's history, and the owners of
     * features that depend on it are notified.
     */
    @Transactional
    public NoteAnswer recordRequirementChange(NoteRequest req) {
        Resolved r = resolveForNote(req);
        String featureKey = !blank(req.featureKey()) ? req.featureKey().trim()
                : r.ctx().feature() != null ? r.ctx().feature().feature().key() : null;
        if (featureKey == null) {
            throw new BadRequestException("当前分支没有关联 Feature，请在 featureKey 里写明是哪个 Feature 的需求变了");
        }
        Long personId = people.byEmail(r.project().id(), req.userEmail()).map(Person::id).orElse(null);
        RequirementChange c = requirements.record(r.project().key(), featureKey.toUpperCase(Locale.ROOT),
                new RequirementService.NewChange(req.summary(), req.reason(), req.requestedBy(), req.requirementVersion()),
                personId, "HARNESS", trim(req.tool(), 40));
        int told = notifications.countForRequirement(c.id());
        String text = "已记录 " + c.featureKey() + " 的需求变更 #" + c.id() + "：" + c.summary()
                + (c.requirementVersion() == null ? "" : "（需求版本更新为 " + c.requirementVersion() + "）")
                + (told == 0 ? "。没有其他 Feature 依赖它，没有通知别人。" : "。已通知 " + told + " 位相关负责人。");
        return new NoteAnswer(r.project().key(), c.featureKey(), text, c.id());
    }

    private Resolved resolveForNote(NoteRequest req) {
        if (req == null || req.repository() == null || blank(req.repository().root())) {
            throw new BadRequestException("repository.root is required");
        }
        Object resolved = resolve(new HookRequest(blank(req.tool()) ? "cli" : req.tool(), "Note", "note", req.project(),
                req.repository(), req.userEmail(), null, null, null, null, null));
        if (resolved instanceof HookResponse unknown) {
            throw new BadRequestException(unknown.message());
        }
        return (Resolved) resolved;
    }

    /**
     * Changes others merged that affect the developer and that they have not handled yet. Injected at session start
     * so nobody has to remember to open the notification page: the AI raises it, and the developer decides.
     */
    private String impactSection(long projectId, long personId) {
        List<Views.NotificationView> open = notifications.open(projectId, personId, CONTEXT_IMPACTS);
        if (open.isEmpty()) {
            return "";
        }
        int total = notifications.countOpen(projectId, personId);
        StringBuilder out = new StringBuilder();
        out.append("### 需要你跟进的上游变更（").append(total).append(" 条未处理）\n\n");
        out.append("别人合入集成分支的这些改动，系统判断会影响到开发者。会话一开始先用一两句话告诉开发者，")
                .append("问 TA 要不要先处理；如果当前任务正好涉及这些模块，写代码前先看一下变更内容。")
                .append("开发者处理完或决定不处理时，用 feature-intelligence 的 `update_impact` 工具把通知标成")
                .append("处理中、已解决（写明怎么适配的）或已忽略（写明原因）。只有开发者同意后才改状态。\n\n");
        open.forEach(n -> out.append(ImpactText.block(n)));
        if (total > open.size()) {
            out.append("\n还有 ").append(total - open.size()).append(" 条，用 `list_impacts` 工具查看全部。\n");
        }
        return out.toString();
    }

    /** The answer to "what do I need to follow up on?" from an AI tool or the command line. */
    public record ImpactsAnswer(String project, String text, List<Views.NotificationView> notifications) {
    }

    @Transactional(readOnly = true)
    public ImpactsAnswer impacts(String projectKey, HookRequest.Repo repository, String userEmail) {
        Project project = projects.getByKey(projectFor(projectKey, repository));
        Person me = identify(project, userEmail);
        List<Views.NotificationView> open = notifications.open(project.id(), me.id(), MAX_LISTED_IMPACTS);
        if (open.isEmpty()) {
            return new ImpactsAnswer(project.key(), me.displayName() + " 目前没有需要跟进的上游变更。", open);
        }
        int total = notifications.countOpen(project.id(), me.id());
        StringBuilder out = new StringBuilder();
        out.append(me.displayName()).append(" 有 ").append(total).append(" 条需要跟进的上游变更：\n\n");
        open.forEach(n -> out.append(ImpactText.block(n)));
        if (total > open.size()) {
            out.append("\n（只列出最近 ").append(open.size()).append(" 条）\n");
        }
        out.append("\n处理完后可以把通知标成处理中、已解决（写明怎么适配的）或已忽略（写明原因）。");
        return new ImpactsAnswer(project.key(), out.toString(), open);
    }

    /** The developer, through their AI tool, moves one of their own notifications. */
    @Transactional
    public ImpactsAnswer updateImpact(String projectKey, HookRequest.Repo repository, String userEmail, long notificationId,
                                      String status, String note) {
        Project project = projects.getByKey(projectFor(projectKey, repository));
        Person me = identify(project, userEmail);
        NotificationStatus target = parseStatus(status);
        Views.NotificationView before = notifications.get(notificationId);
        if (before.recipient() == null || before.recipient().id() != me.id()) {
            throw new NotFoundException("通知 #" + notificationId + " 不是发给 " + me.displayName() + " 的");
        }
        Views.NotificationView after = notifications.transitionFromAgent(notificationId, target, note, me.id());
        String text = "已把通知 #" + after.id() + " 从「" + ImpactText.status(before.status()) + "」改为「"
                + ImpactText.status(after.status()) + "」：" + ImpactText.headline(after);
        return new ImpactsAnswer(project.key(), text, List.of(after));
    }

    private Person identify(Project project, String userEmail) {
        if (blank(userEmail)) {
            throw new BadRequestException("不知道你是谁：请在仓库里设置 git config user.email");
        }
        return people.byEmail(project.id(), userEmail)
                .orElseThrow(() -> new BadRequestException("邮箱 " + userEmail.trim()
                        + " 还没有出现在项目 " + project.key() + " 的提交里，所以还没有发给你的通知"));
    }

    private static NotificationStatus parseStatus(String status) {
        if (blank(status)) {
            throw new BadRequestException("status is required: IN_PROGRESS, RESOLVED, IGNORED or PENDING");
        }
        String s = status.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (s) {
            case "PENDING", "REOPEN", "待处理" -> NotificationStatus.PENDING;
            case "IN_PROGRESS", "INPROGRESS", "处理中" -> NotificationStatus.IN_PROGRESS;
            case "RESOLVED", "DONE", "已解决" -> NotificationStatus.RESOLVED;
            case "IGNORED", "IGNORE", "已忽略" -> NotificationStatus.IGNORED;
            default -> throw new BadRequestException("Unknown status " + status + ": use IN_PROGRESS, RESOLVED, IGNORED or PENDING");
        };
    }

    private static void validate(HookRequest req) {
        if (req == null || blank(req.tool()) || blank(req.sessionId()) || blank(req.event())) {
            throw new BadRequestException("tool, event and sessionId are required");
        }
        if (req.repository() == null || blank(req.repository().root())) {
            throw new BadRequestException("repository.root is required");
        }
        if (req.tool().length() > 40 || req.sessionId().length() > 200) {
            throw new BadRequestException("tool or sessionId too long");
        }
    }

    private long upsertSession(HookRequest req, long projectId, long repositoryId, Long featureId, Long personId,
                               String branch, String stage) {
        boolean start = req.event().equals("SessionStart");
        boolean end = req.event().equals("SessionEnd");
        return jdbc.sql("""
                        insert into harness_session(project_id, repository_id, feature_id, person_id, tool, external_session_id,
                                                    branch_name, stage, model, start_source, ended_at, end_reason, user_email)
                        values (:project, :repo, :feature, :person, :tool, :sid, :branch, :stage, :model, :source,
                                case when :end then now() end, :reason, :email)
                        on conflict (tool, external_session_id) do update set
                            project_id = excluded.project_id,
                            repository_id = excluded.repository_id,
                            feature_id = excluded.feature_id,
                            person_id = coalesce(excluded.person_id, harness_session.person_id),
                            branch_name = excluded.branch_name,
                            stage = excluded.stage,
                            model = coalesce(excluded.model, harness_session.model),
                            user_email = coalesce(excluded.user_email, harness_session.user_email),
                            start_source = case when :start then excluded.start_source else harness_session.start_source end,
                            last_event_at = now(),
                            ended_at = case when :end then now() when :start then null else harness_session.ended_at end,
                            end_reason = case when :end then excluded.end_reason when :start then null else harness_session.end_reason end,
                            version = harness_session.version + 1
                        returning id""")
                .param("project", projectId).param("repo", repositoryId).param("feature", featureId)
                .param("person", personId).param("tool", req.tool()).param("sid", req.sessionId())
                .param("branch", branch).param("stage", stage).param("model", trim(req.model(), 100))
                .param("source", start ? trim(req.source(), 20) : null).param("end", end).param("start", start)
                .param("reason", end ? trim(req.reason(), 60) : null)
                .param("email", req.userEmail() == null || req.userEmail().isBlank() ? null
                        : trim(req.userEmail().trim().toLowerCase(Locale.ROOT), 320))
                .query(Long.class).single();
    }

    /**
     * A developer often opens an AI session before the server knows them or their feature: their first commit and their
     * branch only arrive with the next scan. Link such sessions once that scan has created the person and the feature,
     * so they show up under "my AI sessions" and on the feature. Runs after feature linking and ownership.
     */
    @EventListener
    @Order(30)
    void on(RepositoryScanned event) {
        linkUnresolvedSessions(event.projectId(), event.repositoryId());
    }

    @Transactional
    public int linkUnresolvedSessions(long projectId, long repositoryId) {
        int linked = 0;
        CodeRepository repo = git.repository(repositoryId);
        Project project = projects.getById(projectId);
        List<String> branches = jdbc.sql("""
                        select branch_name from harness_session
                        where repository_id = ? and feature_id is null and branch_name is not null
                        union
                        select branch_name from feature_progress
                        where repository_id = ? and feature_id is null and branch_name is not null""")
                .params(repositoryId, repositoryId).query(String.class).list();
        for (String branch : branches) {
            BranchContext ctx = contexts.resolve(project.key(), repo.name(), branch);
            if (ctx.feature() != null) {
                linked += progress.linkBranch(repositoryId, branch, ctx.feature().feature().id());
                linked += jdbc.sql("""
                                update harness_session set feature_id = ?, version = version + 1
                                where repository_id = ? and branch_name = ? and feature_id is null""")
                        .params(ctx.feature().feature().id(), repositoryId, branch).update();
            }
        }
        List<String> emails = jdbc.sql("""
                        select user_email from harness_session
                        where project_id = ? and person_id is null and user_email is not null
                        union
                        select user_email from feature_progress
                        where project_id = ? and person_id is null and user_email is not null""")
                .params(projectId, projectId).query(String.class).list();
        for (String email : emails) {
            Optional<Person> person = people.resolveOwnerReference(projectId, email);
            if (person.isPresent()) {
                linked += progress.linkPerson(projectId, email, person.get().id());
                linked += jdbc.sql("""
                                update harness_session set person_id = ?, version = version + 1
                                where project_id = ? and user_email = ? and person_id is null""")
                        .params(person.get().id(), projectId, email).update();
            }
        }
        return linked;
    }

    private void recordEdits(long sessionId, CodeRepository repo, HookRequest req) {
        List<String> files = Optional.ofNullable(req.files()).orElse(List.of()).stream()
                .map(HarnessService::cleanPath).filter(Objects::nonNull).distinct().limit(MAX_FILES_PER_EVENT).toList();
        if (files.isEmpty()) {
            return;
        }
        List<CodeModule> modules = git.modulesOfRepository(repo.id());
        Map<String, Long> moduleIdByPath = modules.stream().collect(Collectors.toMap(CodeModule::path, CodeModule::id, (a, b) -> a));
        for (String file : files) {
            String modulePath = ModuleDetector.moduleFor(file, moduleIdByPath.keySet());
            recordEvent(sessionId, "FILE_EDIT", trim(req.toolName(), 60), file, modulePath == null ? null : moduleIdByPath.get(modulePath));
        }
    }

    /** Accepts only repository-relative paths; anything pointing outside the repository is dropped. */
    static String cleanPath(String path) {
        if (path == null || path.isBlank() || path.length() > 500) {
            return null;
        }
        String p = path.replace('\\', '/').replaceFirst("^\\./", "");
        if (p.startsWith("/") || p.matches("^[A-Za-z]:/.*") || Arrays.asList(p.split("/")).contains("..")) {
            return null;
        }
        return p;
    }

    private void recordEvent(long sessionId, String kind, String toolName, String filePath, Long moduleId) {
        jdbc.sql("insert into development_event(session_id, kind, tool_name, file_path, module_id) values (?, ?, ?, ?, ?)")
                .params(sessionId, kind, toolName, filePath, moduleId).update();
    }

    private ContextRenderer.Lookups lookups(long projectId, FeatureDetail detail) {
        if (detail == null) {
            return new ContextRenderer.Lookups(null, Map.of(), Map.of());
        }
        Map<Long, Person> peopleById = people.byId(projectId);
        Function<Long, String> name = id -> id == null || !peopleById.containsKey(id) ? null : peopleById.get(id).displayName();

        Map<Long, String> maintainers = new HashMap<>();
        List<Long> moduleIds = detail.modules().stream().map(FeatureDetail.ModuleLink::moduleId).toList();
        ownership.forModules(moduleIds).stream()
                .filter(o -> o.role() == OwnershipRole.MAINTAINER && o.confirmation() != Confirmation.REJECTED)
                .sorted(Comparator.comparing((ModuleOwnership o) -> o.confirmation() != Confirmation.CONFIRMED)
                        .thenComparing(o -> -o.score()))
                .forEach(o -> maintainers.putIfAbsent(o.moduleId(), name.apply(o.personId())));

        Map<String, String> owners = new HashMap<>();
        detail.dependsOn().forEach(d -> putOwner(owners, projectId, d.featureKey(), name));
        detail.dependedBy().forEach(d -> putOwner(owners, projectId, d.featureKey(), name));
        return new ContextRenderer.Lookups(name.apply(detail.feature().ownerPersonId()), maintainers, owners);
    }

    private void putOwner(Map<String, String> owners, long projectId, String featureKey, Function<Long, String> name) {
        features.find(projectId, featureKey).map(Feature::ownerPersonId).map(name).ifPresent(n -> owners.put(featureKey, n));
    }

    public List<SessionView> sessions(String projectKey, String featureKey, Long personId, int limit) {
        Project project = projects.getByKey(projectKey);
        Long featureId = featureKey == null ? null : features.get(project.id(), featureKey).id();
        List<SessionView> base = jdbc.sql("""
                        select s.id, s.tool, r.name as repo_name, s.branch_name, s.stage, f.feature_key, f.name as feature_name,
                               s.person_id, p.display_name, s.model, s.started_at, s.last_event_at, s.ended_at, s.end_reason
                        from harness_session s
                        left join code_repository r on r.id = s.repository_id
                        left join feature f on f.id = s.feature_id
                        left join person p on p.id = s.person_id
                        where s.project_id = :project
                          and (cast(:feature as bigint) is null or s.feature_id = :feature)
                          and (cast(:person as bigint) is null or s.person_id = :person)
                        order by s.last_event_at desc
                        limit :limit""")
                .param("project", project.id()).param("feature", featureId).param("person", personId)
                .param("limit", Math.max(1, Math.min(limit, 100)))
                .query((rs, i) -> new SessionView(rs.getLong("id"), rs.getString("tool"), rs.getString("repo_name"),
                        rs.getString("branch_name"), rs.getString("stage"), rs.getString("feature_key"),
                        rs.getString("feature_name"), Sql.nullableLong(rs, "person_id"), rs.getString("display_name"),
                        rs.getString("model"), Sql.instant(rs, "started_at"), Sql.instant(rs, "last_event_at"),
                        Sql.instant(rs, "ended_at"), rs.getString("end_reason"), 0, List.of(), List.of()))
                .list();
        if (base.isEmpty()) {
            return base;
        }
        record Edit(long sessionId, String file, String module) {
        }
        List<Long> ids = base.stream().map(SessionView::id).toList();
        Map<Long, List<Edit>> edits = jdbc.sql("""
                        select e.session_id, e.file_path, m.path as module_path
                        from development_event e left join code_module m on m.id = e.module_id
                        where e.kind = 'FILE_EDIT' and e.session_id in (:ids)
                        order by e.occurred_at""")
                .param("ids", ids)
                .query((rs, i) -> new Edit(rs.getLong("session_id"), rs.getString("file_path"), rs.getString("module_path")))
                .list().stream().collect(Collectors.groupingBy(Edit::sessionId));
        return base.stream().map(s -> {
            List<Edit> es = edits.getOrDefault(s.id(), List.of());
            List<String> files = es.stream().map(Edit::file).distinct().limit(20).toList();
            List<String> modules = es.stream().map(Edit::module).filter(Objects::nonNull).distinct().toList();
            return new SessionView(s.id(), s.tool(), s.repository(), s.branch(), s.stage(), s.featureKey(), s.featureName(),
                    s.personId(), s.personName(), s.model(), s.startedAt(), s.lastEventAt(), s.endedAt(), s.endReason(),
                    es.size(), files, modules);
        }).toList();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
