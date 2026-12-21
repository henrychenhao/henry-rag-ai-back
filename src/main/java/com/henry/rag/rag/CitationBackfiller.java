package com.henry.rag.rag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 行内引用 [n] 的程序化补齐（生成后兜底）。
 *
 * <p>模型偶发漏标引用（整段只在末尾标一个、列表项不标、短答案直接省略），
 * 这里对未标引用的实质性结论句，用分词后的词项覆盖率匹配最可能的来源分片：
 * 命中比例达到阈值且句中的每个数字都能在该来源原文中找到时，才在句末标点前补 [n]；
 * 匹配不足则保持原样，宁缺勿错，避免把结论挂到错误来源上。</p>
 *
 * <p>与 {@link GroundingRules} 共用分句、实质性判定与数字边界匹配口径，
 * 补齐后的文本再交给 {@link GroundednessValidator} 校验。</p>
 */
public final class CitationBackfiller {

    /** 句子切分：保留句末标点与换行，便于原样重建文本 */
    private static final Pattern SEGMENT = Pattern.compile("[^。！？!?；;\\r\\n]+[。！？!?；;]*|\\r?\\n+");
    /** 句末标点（可带尾随空白） */
    private static final Pattern TRAILING_DELIM = Pattern.compile("([。！？!?；;]+\\s*)$");
    /** 行内引用 [n]，排除 Markdown 链接 [text](url) 的形式 */
    private static final Pattern INLINE_CITATION = Pattern.compile("\\[(\\d{1,2})\\](?!\\()");

    /** 词项覆盖率门槛：句子中至少这么高比例的词项在来源中出现才补引用 */
    static final double MIN_SCORE = 0.45;
    /** 至少命中的有效词项数（单词语句除外） */
    static final int MIN_MATCHED_TOKENS = 2;

    private CitationBackfiller() {
    }

    /**
     * 为回答中未标引用的实质句补齐 [n]。
     *
     * @param answer     生成完成的完整回答
     * @param references 本轮提供给模型的来源引用
     * @return 补齐后的回答与补齐句数
     */
    public static Result backfill(String answer, List<SourceReference> references) {
        if (answer == null || answer.isBlank() || references == null || references.isEmpty()) {
            return new Result(answer == null ? "" : answer, 0);
        }
        Map<Integer, SourceEntry> sources = buildSources(references);
        if (sources.isEmpty()) {
            return new Result(answer, 0);
        }

        StringBuilder out = new StringBuilder(answer.length() + 32);
        Matcher matcher = SEGMENT.matcher(answer);
        int cursor = 0;
        int filled = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                out.append(answer, cursor, matcher.start());
            }
            String piece = matcher.group();
            cursor = matcher.end();
            if (piece.isBlank() || piece.charAt(0) == '\n' || piece.charAt(0) == '\r') {
                out.append(piece);
                continue;
            }
            String suffix = "";
            Matcher delim = TRAILING_DELIM.matcher(piece);
            String body = piece;
            if (delim.find()) {
                suffix = delim.group(1);
                body = piece.substring(0, delim.start());
            }
            String trimmedBody = body.stripTrailing();
            if (trimmedBody.isBlank()
                    || GroundingRules.hasValidCitation(trimmedBody, sources.keySet())
                    || !GroundingRules.isSubstantive(trimmedBody)) {
                out.append(piece);
                continue;
            }
            Integer best = bestSource(trimmedBody, sources);
            if (best == null) {
                out.append(piece);
                continue;
            }
            out.append(trimmedBody).append('[').append(best).append(']')
                    .append(suffix == null ? "" : suffix.stripLeading());
            filled++;
        }
        if (cursor < answer.length()) {
            out.append(answer, cursor, answer.length());
        }
        return new Result(out.toString(), filled);
    }

    /**
     * 在候选来源中找与句子最匹配的一条；没有达到门槛返回 null。
     */
    static Integer bestSource(String sentence, Map<Integer, SourceEntry> sources) {
        List<String> tokens = ChineseTokenizer.tokenize(sentence);
        if (tokens.isEmpty()) {
            return null;
        }
        Set<String> unique = new LinkedHashSet<>(tokens);
        List<String> numbers = GroundingRules.extractNumbers(sentence);
        double bestScore = 0.0;
        int bestMatched = 0;
        Integer bestIndex = null;
        for (Map.Entry<Integer, SourceEntry> entry : sources.entrySet()) {
            SourceEntry source = entry.getValue();
            // 数字硬约束：句中的每个数字都必须能在该来源原文中找到
            if (!numbers.isEmpty()) {
                boolean allNumbersFound = true;
                for (String number : numbers) {
                    if (!GroundingRules.containsNumberToken(source.normalizedText, number)) {
                        allNumbersFound = false;
                        break;
                    }
                }
                if (!allNumbersFound) {
                    continue;
                }
            }
            int matched = 0;
            for (String token : unique) {
                if (source.tokens.contains(token)) {
                    matched++;
                }
            }
            int minMatched = Math.min(MIN_MATCHED_TOKENS, unique.size());
            if (matched < minMatched) {
                continue;
            }
            double score = matched / (double) unique.size();
            if (score > bestScore || (score == bestScore && matched > bestMatched)) {
                bestScore = score;
                bestMatched = matched;
                bestIndex = entry.getKey();
            }
        }
        if (bestIndex == null || bestScore < MIN_SCORE) {
            return null;
        }
        return bestIndex;
    }

    private static Map<Integer, SourceEntry> buildSources(List<SourceReference> references) {
        Map<Integer, SourceEntry> sources = new LinkedHashMap<>();
        for (SourceReference ref : references) {
            if (ref == null || ref.getIndex() == null) {
                continue;
            }
            StringBuilder text = new StringBuilder();
            if (ref.getContent() != null) {
                text.append(ref.getContent()).append('\n');
            }
            if (ref.getSnippet() != null) {
                text.append(ref.getSnippet());
            }
            if (text.toString().isBlank()) {
                continue;
            }
            String raw = text.toString();
            Set<String> tokens = new LinkedHashSet<>(ChineseTokenizer.tokenize(raw));
            if (tokens.isEmpty()) {
                continue;
            }
            sources.putIfAbsent(ref.getIndex(),
                    new SourceEntry(tokens, GroundingRules.normalizeForNumberMatch(raw)));
        }
        return sources;
    }

    /**
     * 补齐结果。
     *
     * @param answer 补齐后的回答文本
     * @param filled 被补齐 [n] 的句子数
     */
    public record Result(String answer, int filled) {
        public boolean changed() {
            return filled > 0;
        }
    }

    /**
     * 来源分片的匹配视图：词项集合 + 归一化原文（数字边界比对用）。
     */
    static final class SourceEntry {
        private final Set<String> tokens;
        private final String normalizedText;

        SourceEntry(Set<String> tokens, String normalizedText) {
            this.tokens = tokens;
            this.normalizedText = normalizedText;
        }
    }
}
