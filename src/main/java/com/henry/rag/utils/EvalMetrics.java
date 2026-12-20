package com.henry.rag.utils;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 评估与线上观测共用的回答判定规则：拒答识别、引用识别、关键词匹配。
 * 纯函数实现，便于单测与离线评估复用。
 */
public final class EvalMetrics {

    /** 拒答话术：编排器固定拒答话术 + 模型常见「未找到 / 未提及」表述 */
    private static final Pattern REFUSAL = Pattern.compile(
            "暂未检索到|未检索到|未找到|没有找到|未查询到|未提及|没有相关|知识库中暂无|知识库中没有|知识库中未找到"
                    + "|在所选文档中未找到|无法从知识库|没有包含|未包含相关信息");

    /** 有效行内引用 [n]（n 为 1~2 位数字） */
    private static final Pattern CITATION = Pattern.compile("\\[\\d{1,2}]");

    private EvalMetrics() {
    }

    public static boolean isRefusal(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        return REFUSAL.matcher(answer).find();
    }

    public static boolean hasCitation(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        return CITATION.matcher(answer).find();
    }

    /**
     * 答案是否包含期望关键词：忽略大小写、空白与全半角括号差异。
     */
    public static boolean containsKeyword(String answer, String keyword) {
        String normalizedAnswer = normalizeForMatch(answer);
        String normalizedKeyword = normalizeForMatch(keyword);
        if (normalizedKeyword.isEmpty()) {
            return false;
        }
        return normalizedAnswer.contains(normalizedKeyword);
    }

    public static String normalizeForMatch(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT)
                .replace("（", "(")
                .replace("）", ")")
                .replace("：", ":")
                .replace("，", ",")
                .replaceAll("\\s+", "");
    }
}
