package io.featureintel.knowledge;

import io.featureintel.knowledge.LookupResult.Intent;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits a question into its intent and the terms to look for. Deliberately simple and predictable: a fixed list of
 * question words in Chinese and English; whatever is left are the names to match.
 */
record LookupQuery(Intent intent, List<String> terms, List<Frame> frames, String apiMethod, String apiPath) {

    /** One line of a stack trace: where the error passed through. Only frames that may be project code are kept. */
    record Frame(String className, String method, String file, int line) {

        String simpleClassName() {
            int dot = file.lastIndexOf('.');
            return dot > 0 ? file.substring(0, dot) : file;
        }
    }

    LookupQuery(Intent intent, List<String> terms) {
        this(intent, terms, List.of(), null, null);
    }

    /** Java / Kotlin frames: {@code at com.acme.Foo.bar(Foo.java:42)}. */
    private static final Pattern JVM_FRAME = Pattern.compile(
            "([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+)\\.([\\w$<>]+)\\(([\\w$]+\\.(?:java|kt|scala|groovy)):(\\d+)\\)");
    /** Python frames: {@code File "app/pay/fx.py", line 12, in quote}. */
    private static final Pattern PY_FRAME = Pattern.compile("File \"([^\"]+\\.py)\", line (\\d+), in (\\w+)");
    /** Library code is never the answer to "whose bug is this". */
    private static final List<String> LIBRARY_PACKAGES = List.of("java.", "javax.", "jakarta.", "jdk.", "sun.", "com.sun.",
            "kotlin.", "kotlinx.", "scala.", "org.springframework.", "org.apache.", "org.hibernate.", "org.junit.",
            "com.fasterxml.", "io.netty.", "reactor.", "org.eclipse.", "com.google.", "lombok.", "net.bytebuddy.", "org.slf4j.");
    private static final Pattern API = Pattern.compile(
            "(?:\\b(GET|POST|PUT|DELETE|PATCH)\\s+)?(?:https?://[^/\\s]+)?(/[\\w\\-{}.:/]*[A-Za-z][\\w\\-{}.:/]*)(\\?\\S*)?",
            Pattern.CASE_INSENSITIVE);

    private static final Map<Intent, List<String>> INTENT_WORDS = new LinkedHashMap<>();

    static {
        INTENT_WORDS.put(Intent.DEPENDENTS, List.of("被谁依赖", "谁依赖", "依赖了", "依赖", "影响了", "影响", "谁在用", "被谁用", "用到",
                "dependents", "depends on", "depend on", "depends", "depend", "impact", "used by"));
        INTENT_WORDS.put(Intent.RECENT, List.of("最近谁改", "谁改了", "谁改过", "谁改", "最近", "改过", "改了", "修改", "改动", "提交记录", "提交",
                "recently changed", "recent", "changed", "history", "commits", "last change"));
        INTENT_WORDS.put(Intent.OWNER, List.of("是谁做的", "是谁写的", "是谁开发的", "谁做的", "谁写的", "谁开发的", "谁开发", "谁在做", "谁做", "谁写",
                "谁负责", "负责人", "负责", "找谁", "问谁", "维护人", "维护者", "维护", "归属",
                "owned by", "owners", "owner", "owns", "maintainers", "maintainer", "who to ask"));
    }

    /**
     * How testers and users describe a problem ("岗位管理页面报错了"). These words are not names; a question that has them
     * is asking who to send the problem to.
     */
    private static final List<String> PROBLEM_WORDS = List.of("有个bug", "有bug", "出bug", "bug", "报错了", "报错", "出错了", "出错",
            "出问题了", "出问题", "有问题", "问题", "异常", "打不开", "不能用", "用不了", "没反应", "失败了", "失败", "页面", "界面",
            "菜单", "按钮", "点击", "点了", "的时候", "里面", "我在", "error", "broken", "exception", "fails", "failing");

    /** A verb in front of a screen name in a problem report, such as 点 in 点结算 or 打开 in 打开岗位管理. */
    private static final Pattern LEADING_ACTION = Pattern.compile("^(点开|点击|点|打开|进入|使用|用)(?=\\p{IsHan}{2})");

    /** Filler that carries no name; removed after the intent words. */
    private static final List<String> FILLER_CJK = List.of("请问", "帮我", "一下", "是谁", "哪些", "什么", "这个", "那个", "模块", "功能",
            "文件", "类", "谁", "的", "了", "吗", "呢", "查", "看看", "看");
    private static final Set<String> FILLER_WORDS = Set.of("who", "whom", "what", "which", "is", "are", "the", "a", "an", "of",
            "for", "to", "me", "please", "show", "find", "does", "do", "module", "file", "class", "feature");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s,，。?？!！:：;；、()（）\"'“”‘’<>《》]+");

    static LookupQuery parse(String raw) {
        String q = raw == null ? "" : raw.strip();
        List<Frame> frames = frames(q);
        if (!frames.isEmpty()) {
            // A pasted error: the names to look for are the project classes it passed through, first frame first.
            Intent intent = intentOf(q.lines().filter(l -> !JVM_FRAME.matcher(l).find() && !PY_FRAME.matcher(l).find())
                    .findFirst().orElse(""));
            List<String> terms = frames.stream().map(Frame::simpleClassName).distinct().toList();
            return new LookupQuery(intent == null ? Intent.OWNER : intent, terms, frames, null, null);
        }
        Matcher api = API.matcher(q);
        while (api.find()) {
            String path = api.group(2);
            // A file path such as trade-ledger/pom.xml has no leading slash; "/api/x" or "GET /x" is an endpoint.
            boolean endpointLike = api.group(1) != null || path.indexOf('/', 1) > 0;
            if (endpointLike && !path.matches(".*\\.(java|kt|xml|ts|tsx|js|py|go|md|yml|yaml|json|properties)$")) {
                String rest = (q.substring(0, api.start()) + " " + q.substring(api.end())).strip();
                Intent intent = intentOf(rest);
                return new LookupQuery(intent == null ? Intent.OWNER : intent, List.of(path), List.of(),
                        api.group(1) == null ? null : api.group(1).toUpperCase(Locale.ROOT), path);
            }
        }
        String lower = q.toLowerCase(Locale.ROOT);
        Intent intent = null;
        for (var e : INTENT_WORDS.entrySet()) {
            for (String w : e.getValue()) {
                int at = lower.indexOf(w);
                if (at >= 0 && wordBoundary(lower, at, w)) {
                    intent = intent == null ? e.getKey() : intent;
                    lower = lower.substring(0, at) + " " + lower.substring(at + w.length());
                    q = q.substring(0, at) + " " + q.substring(at + w.length());
                }
            }
        }
        boolean problem = false;
        for (String w : PROBLEM_WORDS) {
            int at = lower.indexOf(w);
            while (at >= 0) {
                if (wordBoundary(lower, at, w)) {
                    intent = intent == null ? Intent.OWNER : intent;
                    problem = true;
                    lower = lower.substring(0, at) + " " + lower.substring(at + w.length());
                    q = q.substring(0, at) + " " + q.substring(at + w.length());
                    at = lower.indexOf(w, at);
                } else {
                    at = lower.indexOf(w, at + w.length());
                }
            }
        }
        for (String f : FILLER_CJK) {
            q = q.replace(f, " ");
        }
        List<String> terms = new ArrayList<>();
        for (String t : SEPARATORS.split(q)) {
            // Dots stay inside names such as TradeLedgerService.java; a sentence-ending dot is dropped.
            String term = t.strip().replaceAll("^\\.+|\\.+$", "");
            if (problem) {
                // "我在点结算按钮的时候报错了" leaves "点结算": the leading verb is not part of the name.
                term = LEADING_ACTION.matcher(term).replaceFirst("");
            }
            if (term.isEmpty() || FILLER_WORDS.contains(term.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (!terms.contains(term)) {
                terms.add(term);
            }
        }
        return new LookupQuery(intent == null ? Intent.OVERVIEW : intent, terms);
    }

    private static Intent intentOf(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (var e : INTENT_WORDS.entrySet()) {
            for (String w : e.getValue()) {
                int at = lower.indexOf(w);
                if (at >= 0 && wordBoundary(lower, at, w)) {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    static List<Frame> frames(String text) {
        List<Frame> result = new ArrayList<>();
        Matcher m = JVM_FRAME.matcher(text);
        while (m.find()) {
            String className = m.group(1);
            if (LIBRARY_PACKAGES.stream().noneMatch(className::startsWith)) {
                result.add(new Frame(className, m.group(2), m.group(3), Integer.parseInt(m.group(4))));
            }
        }
        Matcher py = PY_FRAME.matcher(text);
        while (py.find()) {
            String path = py.group(1);
            if (!path.contains("site-packages") && !path.contains("/lib/python")) {
                String file = path.substring(path.lastIndexOf('/') + 1);
                result.add(new Frame(path, py.group(3), file, Integer.parseInt(py.group(2))));
            }
        }
        // Python prints the innermost frame last; JVM traces print it first. Keep the innermost first either way.
        if (result.stream().allMatch(f -> f.file().endsWith(".py"))) {
            java.util.Collections.reverse(result);
        }
        return result;
    }

    /** English intent words must stand alone ("own" inside "download" is not a question word); CJK ones never do. */
    private static boolean wordBoundary(String s, int at, String w) {
        if (!Character.isLetter(w.charAt(0)) || w.charAt(0) > 0x7f) {
            return true;
        }
        boolean before = at == 0 || !Character.isLetterOrDigit(s.charAt(at - 1));
        int end = at + w.length();
        boolean after = end >= s.length() || !Character.isLetterOrDigit(s.charAt(end));
        return before && after;
    }
}
