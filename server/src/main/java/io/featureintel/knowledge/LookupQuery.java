package io.featureintel.knowledge;

import io.featureintel.knowledge.LookupResult.Intent;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Splits a question into its intent and the terms to look for. Deliberately simple and predictable: a fixed list of
 * question words in Chinese and English; whatever is left are the names to match.
 */
record LookupQuery(Intent intent, List<String> terms) {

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

    /** Filler that carries no name; removed after the intent words. */
    private static final List<String> FILLER_CJK = List.of("请问", "帮我", "一下", "是谁", "哪些", "什么", "这个", "那个", "模块", "功能",
            "文件", "类", "谁", "的", "了", "吗", "呢", "查", "看看", "看");
    private static final Set<String> FILLER_WORDS = Set.of("who", "whom", "what", "which", "is", "are", "the", "a", "an", "of",
            "for", "to", "me", "please", "show", "find", "does", "do", "module", "file", "class", "feature");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s,，。?？!！:：;；、()（）\"'“”‘’<>《》]+");

    static LookupQuery parse(String raw) {
        String q = raw == null ? "" : raw.strip();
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
        for (String f : FILLER_CJK) {
            q = q.replace(f, " ");
        }
        List<String> terms = new ArrayList<>();
        for (String t : SEPARATORS.split(q)) {
            // Dots stay inside names such as TradeLedgerService.java; a sentence-ending dot is dropped.
            String term = t.strip().replaceAll("^\\.+|\\.+$", "");
            if (term.isEmpty() || FILLER_WORDS.contains(term.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (!terms.contains(term)) {
                terms.add(term);
            }
        }
        return new LookupQuery(intent == null ? Intent.OVERVIEW : intent, terms);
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
