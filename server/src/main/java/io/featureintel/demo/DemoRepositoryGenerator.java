package io.featureintel.demo;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

/**
 * Generates realistic mock git repositories for a fictional financial trading system.
 * Deterministic for a given seed and base time. All people, emails and code are fictional.
 */
public final class DemoRepositoryGenerator {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public record DemoPerson(String handle, String name) {
        public String email() {
            return handle + "@demo.local";
        }

        PersonIdent ident(Instant at) {
            return new PersonIdent(name, email(), at, ZONE);
        }
    }

    public record DemoModule(String path, String javaPackage, String className, String owner) {
    }

    public record DemoBranch(String name, String author, List<String> modules, int commits, boolean mergedIntoDevelop) {
    }

    public record DemoRepo(String name, List<DemoModule> modules, List<DemoBranch> branches, boolean withRelease) {
    }

    public static final DemoPerson LEAD = new DemoPerson("sun.hao", "孙浩");

    public static final List<DemoPerson> PEOPLE = List.of(
            new DemoPerson("zhang.wei", "张伟"),
            new DemoPerson("li.na", "李娜"),
            new DemoPerson("wang.fang", "王芳"),
            new DemoPerson("liu.yang", "刘洋"),
            new DemoPerson("chen.jie", "陈杰"),
            new DemoPerson("yang.min", "杨敏"),
            new DemoPerson("zhao.lei", "赵磊"),
            new DemoPerson("huang.li", "黄丽"),
            new DemoPerson("zhou.tao", "周涛"),
            new DemoPerson("wu.xin", "吴昕"),
            LEAD);

    public static final List<DemoRepo> REPOS = List.of(
            new DemoRepo("trade-core", List.of(
                    new DemoModule("swap-trade", "com.demo.trade.swap", "SwapTradeService", "zhang.wei"),
                    new DemoModule("trade-ledger", "com.demo.trade.ledger", "TradeLedgerService", "li.na"),
                    new DemoModule("lending", "com.demo.trade.lending", "LendingService", "liu.yang")),
                    List.of(
                            new DemoBranch("feature/FT-001-swap-trade-v2", "zhang.wei", List.of("swap-trade", "swap-trade", "swap-trade", "trade-ledger"), 4, false),
                            new DemoBranch("feature/FT-004-lending-rollover", "liu.yang", List.of("lending"), 2, false),
                            new DemoBranch("feature/FT-003-ledger-reconciliation", "li.na", List.of("trade-ledger"), 2, true)),
                    true),
            new DemoRepo("treasury", List.of(
                    new DemoModule("cashflow", "com.demo.treasury.cashflow", "CashflowService", "wang.fang"),
                    new DemoModule("accounting", "com.demo.treasury.accounting", "AccountingService", "zhou.tao"),
                    new DemoModule("messaging", "com.demo.treasury.messaging", "MessageGateway", "wu.xin")),
                    List.of(
                            new DemoBranch("feature/FT-002-cashflow-rounding", "wang.fang", List.of("cashflow"), 3, false),
                            new DemoBranch("bugfix/FT-009-swift-mt300-format", "wu.xin", List.of("messaging"), 1, false)),
                    false),
            new DemoRepo("platform", List.of(
                    new DemoModule("common-framework", "com.demo.platform.common", "CommonFramework", "chen.jie"),
                    new DemoModule("rule-engine", "com.demo.platform.rules", "RuleEngine", "yang.min"),
                    new DemoModule("credit", "com.demo.platform.credit", "CreditService", "zhao.lei"),
                    new DemoModule("limit", "com.demo.platform.limit", "LimitService", "huang.li")),
                    List.of(
                            new DemoBranch("feature/FT-001-swap-limit-check", "zhang.wei", List.of("limit", "limit"), 2, false),
                            new DemoBranch("feature/FT-005-rule-engine-dsl", "yang.min", List.of("rule-engine"), 3, false),
                            new DemoBranch("experiment/perf-tuning", "chen.jie", List.of("common-framework"), 1, false)),
                    false));

    private final long seed;
    private final Instant base;

    /**
     * @param base "now" of the scenario: history spans ~200 days before it
     */
    public DemoRepositoryGenerator(long seed, Instant base) {
        this.seed = seed;
        this.base = base;
    }

    /** Creates every demo repository under {@code directory}; returns name → path. */
    public Map<String, Path> generate(Path directory) {
        Map<String, Path> result = new LinkedHashMap<>();
        for (DemoRepo repo : REPOS) {
            result.put(repo.name(), generate(directory.resolve(repo.name()), repo));
        }
        return result;
    }

    private Path generate(Path dir, DemoRepo spec) {
        Random rnd = new Random(seed ^ spec.name().hashCode());
        try {
            Files.createDirectories(dir);
            try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call()) {
                var config = git.getRepository().getConfig();
                config.setString("user", null, "name", LEAD.name());
                config.setString("user", null, "email", LEAD.email());
                // Demo history must not depend on the machine's signing setup.
                config.setBoolean("commit", null, "gpgsign", false);
                config.setBoolean("tag", null, "gpgsign", false);
                config.save();

                Instant t = base.minus(Duration.ofDays(200));
                writeSkeleton(dir, spec);
                commitAll(git, LEAD, t, "Initial project skeleton for " + spec.name(), null);
                git.branchCreate().setName("develop").call();
                git.checkout().setName("develop").call();

                List<RevCommit> history = new ArrayList<>();
                int total = 34 + rnd.nextInt(10);
                for (int i = 0; i < total; i++) {
                    t = t.plus(Duration.ofHours(90 + rnd.nextInt(60)));
                    if (t.isAfter(base.minus(Duration.ofDays(12)))) {
                        break;
                    }
                    DemoModule module = spec.modules().get(rnd.nextInt(spec.modules().size()));
                    DemoPerson author = authorFor(module, t, rnd);
                    int lines = 1 + rnd.nextInt(6);
                    appendChange(dir, module, lines, i);
                    DemoPerson reviewer = rnd.nextDouble() < 0.65 ? reviewerFor(module, author, t, rnd) : null;
                    history.add(commitAll(git, author, t, summary(module, rnd), reviewer));
                }

                // main = released state (about two thirds of develop's history).
                RevCommit released = history.get(history.size() * 2 / 3);
                git.branchCreate().setName("main").setForce(true).setStartPoint(released).call();
                if (spec.withRelease()) {
                    git.branchCreate().setName("release/2026.11").setStartPoint(released).call();
                }

                for (DemoBranch b : spec.branches()) {
                    git.checkout().setName("develop").call();
                    git.checkout().setCreateBranch(true).setName(b.name()).call();
                    Instant bt = base.minus(Duration.ofDays(10));
                    DemoPerson author = person(b.author());
                    for (int i = 0; i < b.commits(); i++) {
                        bt = bt.plus(Duration.ofHours(20 + rnd.nextInt(30)));
                        String modulePath = b.modules().get(i % b.modules().size());
                        DemoModule module = spec.modules().stream().filter(m -> m.path().equals(modulePath)).findFirst().orElseThrow();
                        appendChange(dir, module, 2 + rnd.nextInt(4), 1000 + i + b.name().hashCode() % 97);
                        commitAll(git, author, bt, "[" + featureKey(b.name()) + "] " + summary(module, rnd), null);
                    }
                    if (b.mergedIntoDevelop()) {
                        git.checkout().setName("develop").call();
                        git.merge().include(git.getRepository().resolve(b.name()))
                                .setFastForward(MergeCommand.FastForwardMode.NO_FF)
                                .setMessage("Merge branch '" + b.name() + "' into develop").call();
                    }
                }
                git.checkout().setName("develop").call();
            }
            return dir;
        } catch (GitAPIException e) {
            throw new IllegalStateException("Demo repository generation failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Owners write most of their module. The limit module was handed over from huang.li to zhao.lei about half a year
     * ago, but CODEOWNERS still names huang.li: the map should show zhao.lei as the inferred maintainer next to the
     * stale CODEOWNERS entry.
     */
    private DemoPerson authorFor(DemoModule module, Instant at, Random rnd) {
        if (module.path().equals("limit") && at.isAfter(base.minus(Duration.ofDays(180)))) {
            return person(rnd.nextDouble() < 0.85 ? "zhao.lei" : "zhou.tao");
        }
        if (rnd.nextDouble() < 0.72) {
            return person(module.owner());
        }
        List<DemoPerson> others = PEOPLE.stream().filter(p -> !p.handle().equals(module.owner()) && p != LEAD).toList();
        return others.get(rnd.nextInt(others.size()));
    }

    private DemoPerson reviewerFor(DemoModule module, DemoPerson author, Instant at, Random rnd) {
        if (module.path().equals("limit") && at.isAfter(base.minus(Duration.ofDays(180)))) {
            // After the hand-over zhao.lei reviews others' limit changes; the lead reviews zhao.lei's own.
            return author.handle().equals("zhao.lei") ? LEAD : person("zhao.lei");
        }
        if (!author.handle().equals(module.owner()) && rnd.nextDouble() < 0.6) {
            return person(module.owner());
        }
        return LEAD;
    }

    static DemoPerson person(String handle) {
        return PEOPLE.stream().filter(p -> p.handle().equals(handle)).findFirst().orElseThrow();
    }

    private static String featureKey(String branch) {
        String rest = branch.substring(branch.indexOf('/') + 1);
        String[] parts = rest.split("-");
        return parts[0] + "-" + parts[1];
    }

    private static final String[] VERBS = {"Add", "Fix", "Refactor", "Validate", "Optimise", "Handle", "Support"};
    private static final String[] TOPICS = {"settlement date", "notional rounding", "holiday calendar", "currency pair",
            "counterparty check", "audit log", "retry policy", "rate fixing", "batch job", "error codes"};

    private static String summary(DemoModule module, Random rnd) {
        return VERBS[rnd.nextInt(VERBS.length)] + " " + TOPICS[rnd.nextInt(TOPICS.length)] + " in " + module.path();
    }

    private static void writeSkeleton(Path dir, DemoRepo spec) throws IOException {
        StringBuilder modules = new StringBuilder();
        for (DemoModule m : spec.modules()) {
            modules.append("        <module>").append(m.path()).append("</module>\n");
            write(dir.resolve(m.path()).resolve("pom.xml"), """
                    <project><modelVersion>4.0.0</modelVersion>
                      <parent><groupId>com.demo</groupId><artifactId>%s</artifactId><version>1.0.0</version></parent>
                      <artifactId>%s</artifactId>
                    </project>
                    """.formatted(spec.name(), m.path()));
            write(sourceFile(dir, m), """
                    package %s;

                    /** Demo code for the Feature Intelligence sample project. Not real business logic. */
                    public class %s {
                    """.formatted(m.javaPackage(), m.className()));
            write(testFile(dir, m, m.className() + "Test"), """
                    package %s;

                    /** Demo unit test. Not real business logic. */
                    class %sTest {
                    """.formatted(m.javaPackage(), m.className()));
            write(testFile(dir, m, flowTestName(m)), """
                    package %s;

                    /** Demo end-to-end flow test for the %s module. Not real business logic. */
                    class %s {
                    """.formatted(m.javaPackage(), m.path(), flowTestName(m)));
        }
        write(dir.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion>
                  <groupId>com.demo</groupId><artifactId>%s</artifactId><version>1.0.0</version><packaging>pom</packaging>
                  <modules>
                %s  </modules>
                </project>
                """.formatted(spec.name(), modules));
        StringBuilder owners = new StringBuilder("# Demo CODEOWNERS (fictional people)\n* @" + LEAD.handle() + "\n");
        for (DemoModule m : spec.modules()) {
            owners.append("/").append(m.path()).append("/ @").append(m.owner()).append("\n");
        }
        write(dir.resolve(".github/CODEOWNERS"), owners.toString());
        write(dir.resolve("README.md"), "# " + spec.name() + "\n\nFictional demo repository generated by Feature Intelligence.\n");
    }

    private static void appendChange(Path dir, DemoModule module, int methods, int seq) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < methods; i++) {
            int n = Math.abs(seq * 31 + i);
            sb.append("\n    // change ").append(n).append("\n")
                    .append("    public int check").append(n).append("(int value) {\n")
                    .append("        return value + ").append(n % 17).append(";\n")
                    .append("    }\n");
        }
        Files.writeString(sourceFile(dir, module), sb.toString(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        // Tests move with the code, as in a real team: larger changes update the unit test, every third one the
        // module's flow test. Deterministic, so the demo history (and every test that reads it) stays reproducible.
        if (methods >= 3) {
            Files.writeString(testFile(dir, module, module.className() + "Test"),
                    "\n    // covers change " + Math.abs(seq * 31) + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
        if (Math.floorMod(seq, 3) == 0) {
            Files.writeString(testFile(dir, module, flowTestName(module)),
                    "\n    // flow covers change " + Math.abs(seq * 31) + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
    }

    private static Path testFile(Path dir, DemoModule m, String className) {
        return dir.resolve(m.path()).resolve("src/test/java").resolve(m.javaPackage().replace('.', '/')).resolve(className + ".java");
    }

    /** "trade-ledger" → "TradeLedgerFlowIT": a test that does not follow the class-name convention. */
    static String flowTestName(DemoModule m) {
        StringBuilder sb = new StringBuilder();
        for (String part : m.path().split("-")) {
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.append("FlowIT").toString();
    }

    private static Path sourceFile(Path dir, DemoModule m) {
        return dir.resolve(m.path()).resolve("src/main/java").resolve(m.javaPackage().replace('.', '/')).resolve(m.className() + ".java");
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static RevCommit commitAll(Git git, DemoPerson author, Instant at, String message, DemoPerson reviewer) throws GitAPIException {
        git.add().addFilepattern(".").call();
        String full = reviewer == null ? message : message + "\n\nReviewed-by: " + reviewer.name() + " <" + reviewer.email() + ">";
        return git.commit().setAuthor(author.ident(at)).setCommitter(author.ident(at)).setMessage(full).setSign(false).call();
    }

    /** Changes that reached the platform repository's develop branch after the first scan. */
    public record Activity(String ruleEngineMerge, String limitChange) {
    }

    /**
     * Simulates recent integration activity in the platform repository: yang.min merges the rule engine DSL branch
     * into develop, and liu.yang commits a limit change straight to develop.
     */
    public static Activity simulateIntegration(Path platform, Instant base) {
        DemoRepo spec = REPOS.stream().filter(r -> r.name().equals("platform")).findFirst().orElseThrow();
        DemoModule limit = spec.modules().stream().filter(m -> m.path().equals("limit")).findFirst().orElseThrow();
        try (Git git = Git.open(platform.toFile())) {
            git.checkout().setName("develop").call();
            git.merge().include(git.getRepository().resolve("feature/FT-005-rule-engine-dsl"))
                    .setFastForward(MergeCommand.FastForwardMode.NO_FF).setCommit(false).call();
            DemoPerson yang = person("yang.min");
            Instant mergeAt = base.minus(Duration.ofHours(26));
            RevCommit merge = git.commit().setAuthor(yang.ident(mergeAt)).setCommitter(yang.ident(mergeAt))
                    .setMessage("Merge branch 'feature/FT-005-rule-engine-dsl' into develop").setSign(false).call();

            appendChange(platform, limit, 3, 7001);
            RevCommit change = commitAll(git, person("liu.yang"), base.minus(Duration.ofHours(20)),
                    "[FT-008] Release limit on early termination of lending deals", null);
            return new Activity(merge.getName(), change.getName());
        } catch (GitAPIException e) {
            throw new IllegalStateException("Demo activity failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The lead reverts a commit on the platform repository's develop branch, as after a failed build. */
    public static String revert(Path platform, String sha, Instant base) {
        try (Git git = Git.open(platform.toFile())) {
            git.checkout().setName("develop").call();
            RevCommit reverted = git.revert().include(git.getRepository().resolve(sha)).call();
            Instant at = base.minus(Duration.ofHours(2));
            RevCommit amended = git.commit().setAmend(true).setAuthor(LEAD.ident(at)).setCommitter(LEAD.ident(at))
                    .setMessage(reverted.getFullMessage()).setSign(false).call();
            return amended.getName();
        } catch (GitAPIException e) {
            throw new IllegalStateException("Demo revert failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
