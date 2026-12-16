package io.featureintel.demo;

import io.featureintel.feature.FeatureService;
import io.featureintel.feature.FeatureService.CreateFeature;
import io.featureintel.feature.FeatureStatus;
import io.featureintel.git.CodeModule;
import io.featureintel.git.CodeRepository;
import io.featureintel.git.GitQueries;
import io.featureintel.git.RepositoryService;
import io.featureintel.git.ScanReport;
import io.featureintel.git.ScanService;
import io.featureintel.impact.CiStatusService;
import io.featureintel.impact.NotificationService;
import io.featureintel.impact.NotificationStatus;
import io.featureintel.impact.Views;
import io.featureintel.people.PersonService;
import io.featureintel.progress.ProgressService;
import io.featureintel.progress.RequirementService;
import io.featureintel.project.BusinessDomain;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/**
 * Creates the "fintrade" demo project: mock git repositories, business domains, a feature catalog
 * and dependencies, then scans everything. Some owners are left unset on purpose so the
 * inference (from feature branches) is visible.
 */
@Service
public class DemoBootstrapService {

    public static final String PROJECT_KEY = "fintrade";

    public record DemoSummary(String projectKey, List<ScanReport> scans, int features) {
    }

    private record FeatureSpec(String key, String name, String domain, String owner, String homeModule,
                               String description, List<String> dependsOn) {
    }

    private static final List<FeatureSpec> FEATURES = List.of(
            new FeatureSpec("FT-001", "互换交易", "交易业务", null, null, "利率互换、货币互换的交易录入、定价与生命周期管理",
                    List.of("FT-002", "FT-003", "FT-005", "FT-006", "FT-007", "FT-008")),
            new FeatureSpec("FT-002", "现金流", "资金业务", null, null, "交易现金流生成、轧差与结算日计算", List.of("FT-006")),
            new FeatureSpec("FT-003", "交易台账", "交易业务", "li.na", "trade-core:trade-ledger", "交易台账登记、对账与查询", List.of("FT-006")),
            new FeatureSpec("FT-004", "拆借", "资金业务", null, null, "同业拆借交易与展期", List.of("FT-002", "FT-007", "FT-008")),
            new FeatureSpec("FT-005", "规则引擎", "公共能力", null, null, "交易校验与定价规则的配置化执行", List.of("FT-006")),
            new FeatureSpec("FT-006", "公共框架", "公共能力", "chen.jie", "platform:common-framework", "通用基础设施：日历、审计、错误码", List.of()),
            new FeatureSpec("FT-007", "授信", "公共能力", "zhao.lei", "platform:credit", "交易对手授信检查", List.of("FT-005")),
            new FeatureSpec("FT-008", "额度", "公共能力", "huang.li", "platform:limit", "额度占用、释放与预警", List.of("FT-007")),
            new FeatureSpec("FT-010", "账务", "资金业务", "zhou.tao", "treasury:accounting", "会计分录生成与总账对接", List.of("FT-002", "FT-003")));

    private static final List<String> DOMAINS = List.of("交易业务", "资金业务", "公共能力");

    private final ProjectService projects;
    private final RepositoryService repositories;
    private final ScanService scans;
    private final FeatureService features;
    private final PersonService people;
    private final GitQueries git;
    private final DemoProperties properties;
    private final JdbcClient jdbc;
    private final CiStatusService ci;
    private final NotificationService notifications;

    private final ProgressService progress;
    private final RequirementService requirements;

    DemoBootstrapService(ProjectService projects, RepositoryService repositories, ScanService scans, FeatureService features,
                         PersonService people, GitQueries git, DemoProperties properties, JdbcClient jdbc,
                         CiStatusService ci, NotificationService notifications, ProgressService progress,
                         RequirementService requirements) {
        this.progress = progress;
        this.requirements = requirements;
        this.projects = projects;
        this.repositories = repositories;
        this.scans = scans;
        this.features = features;
        this.people = people;
        this.git = git;
        this.properties = properties;
        this.jdbc = jdbc;
        this.ci = ci;
        this.notifications = notifications;
    }

    public boolean exists() {
        return projects.findByKey(PROJECT_KEY).isPresent();
    }

    /** Generates the demo. With {@code reset}, an existing demo project and its repositories are replaced. */
    @Transactional
    public DemoSummary bootstrap(boolean reset) {
        Optional<Project> existing = projects.findByKey(PROJECT_KEY);
        if (existing.isPresent()) {
            if (!reset) {
                return new DemoSummary(PROJECT_KEY, List.of(), features.list(existing.get().id()).size());
            }
            jdbc.sql("delete from project where id = ?").param(existing.get().id()).update();
        }
        Instant base = Instant.now();
        Path dir = properties.directory().resolve(PROJECT_KEY);
        try {
            FileSystemUtils.deleteRecursively(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Path> repoPaths = new DemoRepositoryGenerator(42L, base).generate(dir);

        Project project = projects.create(PROJECT_KEY, "金融交易系统（演示）",
                "模拟的金融交易研发项目：3 个仓库、11 位虚构开发者，用于演示 Feature Intelligence。所有数据均为虚构。");
        Map<String, BusinessDomain> domains = new LinkedHashMap<>();
        for (int i = 0; i < DOMAINS.size(); i++) {
            domains.put(DOMAINS.get(i), projects.ensureDomain(project.id(), DOMAINS.get(i), i));
        }
        repoPaths.forEach((name, path) -> repositories.register(PROJECT_KEY, name, path.toString(), List.of("develop")));

        // People appear through git identities; resolve them up front so owners can be assigned.
        for (DemoRepositoryGenerator.DemoPerson p : DemoRepositoryGenerator.PEOPLE) {
            people.resolveIdentity(project.id(), p.email(), p.name());
            // Fictional work-chat handles, so the demo shows how a lookup leads to a direct message.
            people.setChatHandleByEmail(p.email(), p.email().substring(0, p.email().indexOf('@')));
        }
        for (FeatureSpec f : FEATURES) {
            Long owner = f.owner() == null ? null
                    : people.resolveOwnerReference(project.id(), f.owner() + "@demo.local").orElseThrow().id();
            features.create(PROJECT_KEY, new CreateFeature(f.key(), f.name(), f.description(),
                    domains.get(f.domain()).id(), owner, FeatureStatus.ACTIVE));
        }
        for (FeatureSpec f : FEATURES) {
            for (String dep : f.dependsOn()) {
                features.addDependency(PROJECT_KEY, f.key(), dep, null);
            }
        }

        List<ScanReport> reports = scans.scanProject(PROJECT_KEY);

        Map<String, Long> moduleIds = new HashMap<>();
        for (CodeModule m : git.modules(project.id())) {
            moduleIds.put(m.repositoryName() + ":" + m.path(), m.id());
        }
        for (FeatureSpec f : FEATURES) {
            if (f.homeModule() != null) {
                features.linkModule(PROJECT_KEY, f.key(), moduleIds.get(f.homeModule()));
            }
        }
        simulateRecentActivity(project, repoPaths.get("platform"), base);
        simulateProgressNotes(project);
        return new DemoSummary(PROJECT_KEY, reports, features.list(project.id()).size());
    }

    /**
     * Shows the change notification flow: two changes reach develop (one merge, one direct commit), CI reports on
     * both, a few recipients react, then the failing change is reverted, which closes its open notifications.
     */
    private void simulateRecentActivity(Project project, Path platform, Instant base) {
        long platformId = git.repositories(project.id()).stream().filter(r -> r.name().equals("platform"))
                .findFirst().orElseThrow().id();
        DemoRepositoryGenerator.Activity activity = DemoRepositoryGenerator.simulateIntegration(platform, base);
        ci.record(platformId, activity.ruleEngineMerge(), "build", "success", null);
        ci.record(platformId, activity.limitChange(), "build", "failure", null);
        scans.scan(platformId);

        long zhao = people.resolveOwnerReference(project.id(), "zhao.lei@demo.local").orElseThrow().id();
        for (Views.NotificationView n : notifications.list(project.id(), zhao, NotificationStatus.PENDING, 50)) {
            if (n.change() == null) {
                continue;
            }
            if (n.change().sha().equals(activity.limitChange())) {
                notifications.transition(n.id(), NotificationStatus.RESOLVED, "已核对：授信检查只读额度余额，这次改动不影响授信。", zhao, null);
            } else if (n.change().sha().equals(activity.ruleEngineMerge())) {
                notifications.transition(n.id(), NotificationStatus.IN_PROGRESS, null, zhao, null);
            }
        }

        String revert = DemoRepositoryGenerator.revert(platform, activity.limitChange(), base);
        ci.record(platformId, revert, "build", "success", null);
        scans.scan(platformId);
    }

    /**
     * What developers' AI tools would have written down: progress notes (one with a blocker) and a requirement change of
     * the rule engine, which notifies the owners of the features that depend on it. All fictional.
     */
    private void simulateProgressNotes(Project project) {
        note(project, "FT-003", "li.na", "交易台账对账查询接口完成，支持按交易日和对手方筛选", "补分页和导出", null,
                "对账按交易日切分，不跨日合并");
        note(project, "FT-008", "huang.li", "额度预警规则草稿完成，阈值先按 80% 配置", "接入授信检查",
                "等授信组确认预警阈值口径", null);
        long chen = people.resolveOwnerReference(project.id(), "chen.jie@demo.local").orElseThrow().id();
        requirements.record(PROJECT_KEY, "FT-005", new RequirementService.NewChange("规则支持按币种分别生效",
                "外币交易需要单独的校验规则", "产品 王芳", "v2.1"), chen, "HARNESS", "demo");
    }

    private void note(Project project, String featureKey, String person, String summary, String next, String blockers,
                      String decisions) {
        long personId = people.resolveOwnerReference(project.id(), person + "@demo.local").orElseThrow().id();
        progress.record(new ProgressService.Origin(project.id(), features.get(project.id(), featureKey).id(), personId,
                        null, null, person + "@demo.local", "demo"),
                new ProgressService.NewEntry(summary, next, blockers, decisions));
    }

    public List<CodeRepository> repositories() {
        return git.repositories(projects.getByKey(PROJECT_KEY).id());
    }
}
