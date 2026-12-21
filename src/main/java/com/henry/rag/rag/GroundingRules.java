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
 * 回答忠实度的确定性校验规则（不调用大模型）：
 * <ol>
 *   <li><b>数字一致性</b>：回答里出现的数字必须能在引用资料原文中找到，避免模型改写金额、人数、比例；</li>
 *   <li><b>引用覆盖</b>：承载事实的结论句应至少标注一个有效来源编号 [n]；</li>
 *   <li>纯文本规则，零额外延迟，作为大模型语义核查的兜底与补充。</li>
 * </ol>
 */
public final class GroundingRules {

    /** 少于该长度的句子视为过渡语，不做引用覆盖要求 */
    private static final int MIN_SENTENCE_CHARS = 8;
    /** 单类问题最多返回条数，避免校验提示淹没回答 */
    private static final int MAX_ISSUES_PER_TYPE = 4;

    private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,2})\\](?!\\()");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final Pattern MD_LINK = Pattern.compile("!?\\[([^\\]]*)]\\([^)]*\\)");
    /** 识别行首序号：1. / 1、/ 1) / （1） / 全角 1） 等，以及无序列表符号 */
    private static final Pattern LIST_MARKER = Pattern.compile(
            "^\\s*(?:[（(]?\\d{1,2}[)）.．、）](?!\\d)\\s*|[-*+]\\s+)");
    private static final Pattern HEADING = Pattern.compile("^\\s*#{1,6}\\s+");
    private static final Pattern THOUSAND_SEP = Pattern.compile("(?<=\\d),(?=\\d{3}(?!\\d))");
    private static final Pattern TRANSITION_PREFIX = Pattern.compile(
            "^(您好|你好|感谢|希望|综上|总之|以上|如需|如您|如果您|建议|温馨提示|请注意)");
    /** 拒答 / 无信息话术：本身不含资料事实，不要求标注 [n] */
    private static final Pattern REFUSAL_SENTENCE = Pattern.compile(
            "(未找到(相关|该|此)?(信息|内容|资料|数据)|没有找到(相关|该|此)?(信息|内容|资料|数据)|"
                    + "未检索到|没有检索到|未查询到|没有查到|查不到|无法回答|无法确认|"
                    + "知识库中?(暂)?未|资料中?(并)?没有|没有提到|未提及|未涉及|不包含(相关|该)?(信息|内容|资料))");

    private GroundingRules() {
    }

    /**
     * 对一条完整回答做规则校验（默认要求实质结论句标注引用）。
     */
    public static List<GroundingIssue> check(String answer, List<SourceReference> references) {
        return check(answer, references, true);
    }

    /**
     * 对一条完整回答做规则校验。
     *
     * @param requireCitations 是否要求实质结论句标注 [n]；结构化查询等以数据表为主的回答可关闭引用覆盖检查
     */
    public static List<GroundingIssue> check(String answer, List<SourceReference> references,
                                             boolean requireCitations) {
        List<GroundingIssue> issues = new ArrayList<>();
        if (answer == null || answer.isBlank() || references == null || references.isEmpty()) {
            return issues;
        }
        Map<Integer, SourceReference> refMap = new LinkedHashMap<>();
        for (SourceReference ref : references) {
            if (ref != null && ref.getIndex() != null) {
                refMap.put(ref.getIndex(), ref);
            }
        }
        if (refMap.isEmpty()) {
            return issues;
        }
        String allSourceText = normalizeForNumberMatch(joinSources(refMap.values()));

        List<String> sentences = splitSentences(answer);
        int numberCount = 0;
        int citationCount = 0;
        for (String sentence : sentences) {
            if (sentence.isBlank()) {
                continue;
            }
            List<Integer> cited = validCitations(sentence, refMap);
            // 1) 数字一致性：回答中的每个数字都应出现在资料原文中
            if (numberCount < MAX_ISSUES_PER_TYPE) {
                for (String token : extractNumbers(sentence)) {
                    if (!containsNumberToken(allSourceText, token)) {
                        issues.add(GroundingIssue.builder()
                                .type(GroundingIssue.TYPE_NUMBER)
                                .sentence(truncate(sentence, 100))
                                .detail("数字「" + token + "」未在引用资料中找到依据")
                                .sources(cited)
                                .build());
                        numberCount++;
                        if (numberCount >= MAX_ISSUES_PER_TYPE) {
                            break;
                        }
                    }
                }
            }
            // 2) 引用覆盖：实质性的结论句必须有引用编号；拒答 / 无信息话术不含资料事实，豁免
            if (requireCitations && citationCount < MAX_ISSUES_PER_TYPE
                    && isSubstantive(sentence) && cited.isEmpty()
                    && !isRefusal(sentence)) {
                issues.add(GroundingIssue.builder()
                        .type(GroundingIssue.TYPE_CITATION)
                        .sentence(truncate(sentence, 100))
                        .detail("该结论句未标注来源编号")
                        .sources(List.of())
                        .build());
                citationCount++;
            }
        }
        return issues;
    }

    /**
     * 按换行与中文/英文句末标点切分句子，忽略代码块内容。
     */
    static List<String> splitSentences(String answer) {
        List<String> sentences = new ArrayList<>();
        if (answer == null || answer.isBlank()) {
            return sentences;
        }
        String text = answer.replaceAll("(?s)```.*?```", " ");
        String[] raw = text.split("(?<=[。！？!?；;])|\\r?\\n+");
        for (String piece : raw) {
            String sentence = piece == null ? "" : piece.strip();
            if (!sentence.isEmpty()) {
                sentences.add(sentence);
            }
        }
        return sentences;
    }

    /**
     * 提取一句中的有效引用编号（去重，保持出现顺序）。
     */
    public static List<Integer> citedIndexes(String sentence) {
        List<Integer> result = new ArrayList<>();
        if (sentence == null || sentence.isEmpty()) {
            return result;
        }
        Matcher matcher = CITATION.matcher(sentence);
        while (matcher.find()) {
            int n = Integer.parseInt(matcher.group(1));
            if (!result.contains(n)) {
                result.add(n);
            }
        }
        return result;
    }

    /**
     * 句子中是否存在落在有效来源编号集合内的 [n]。
     */
    static boolean hasValidCitation(String sentence, Set<Integer> validIndexes) {
        if (sentence == null || sentence.isEmpty() || validIndexes == null || validIndexes.isEmpty()) {
            return false;
        }
        for (Integer n : citedIndexes(sentence)) {
            if (validIndexes.contains(n)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 去掉行内引用标记 [n]（保留 Markdown 链接）。
     */
    public static String stripCitations(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return CITATION.matcher(text).replaceAll("");
    }

    /**
     * 提取句子中的数字 token，已排除引用编号、行首列表序号与 Markdown 链接地址。
     */
    public static List<String> extractNumbers(String sentence) {
        Set<String> numbers = new LinkedHashSet<>();
        if (sentence == null || sentence.isBlank()) {
            return new ArrayList<>();
        }
        String text = stripCitations(sentence);
        text = MD_LINK.matcher(text).replaceAll("$1");
        text = text.replaceAll("`[^`]*`", " ");
        text = toHalfWidthDigits(text);
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String cleaned = HEADING.matcher(line).replaceFirst("");
            cleaned = LIST_MARKER.matcher(cleaned).replaceFirst("");
            cleaned = THOUSAND_SEP.matcher(cleaned).replaceAll("");
            Matcher matcher = NUMBER.matcher(cleaned);
            while (matcher.find()) {
                String token = normalizeToken(matcher.group());
                if (!token.isEmpty()) {
                    numbers.add(token);
                }
            }
        }
        return new ArrayList<>(numbers);
    }

    /**
     * 归一化文本用于数字比对：全角数字转半角、去千分位逗号、统一百分号。
     */
    static String normalizeForNumberMatch(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String result = toHalfWidthDigits(text);
        result = result.replace('％', '%');
        result = THOUSAND_SEP.matcher(result).replaceAll("");
        return result;
    }

    /**
     * 按数字边界匹配，避免「50」误命中「500」「0.50」。
     */
    static boolean containsNumberToken(String normalizedSource, String token) {
        if (normalizedSource == null || normalizedSource.isEmpty() || token == null || token.isEmpty()) {
            return false;
        }
        Pattern pattern = Pattern.compile("(?<![0-9.])" + Pattern.quote(token) + "(?![0-9]|\\.\\d)");
        return pattern.matcher(normalizedSource).find();
    }

    /**
     * 是否为需要标注来源的实质性结论句（跳过标题、表格分隔线、引导语、致谢/建议等过渡语）。
     */
    static boolean isSubstantive(String sentence) {
        if (sentence == null) {
            return false;
        }
        String s = sentence.strip();
        if (s.isEmpty() || HEADING.matcher(s).find()) {
            return false;
        }
        if (s.matches("^\\|?[\\s:|-]+\\|?$") || s.matches("^-{3,}$")) {
            return false;
        }
        String plain = stripCitations(s)
                .replaceAll("[`*_>#\\[\\]()|]", " ")
                .replaceAll("\\s+", "")
                .strip();
        if (plain.length() < MIN_SENTENCE_CHARS) {
            return false;
        }
        if (plain.endsWith("：") || plain.endsWith(":")) {
            return false;
        }
        boolean hasNumber = !extractNumbers(s).isEmpty();
        return !(TRANSITION_PREFIX.matcher(plain).find() && !hasNumber);
    }

    /**
     * 是否为拒答 / 无信息话术（如「知识库中未找到相关信息」），这类句子不含资料事实，无需标注来源。
     */
    static boolean isRefusal(String sentence) {
        return sentence != null && REFUSAL_SENTENCE.matcher(sentence).find();
    }

    private static List<Integer> validCitations(String sentence, Map<Integer, SourceReference> refMap) {
        List<Integer> valid = new ArrayList<>();
        for (Integer n : citedIndexes(sentence)) {
            if (refMap.containsKey(n)) {
                valid.add(n);
            }
        }
        return valid;
    }

    private static String joinSources(Iterable<SourceReference> references) {
        StringBuilder sb = new StringBuilder();
        for (SourceReference ref : references) {
            if (ref == null) {
                continue;
            }
            if (ref.getContent() != null) {
                sb.append(ref.getContent()).append('\n');
            }
            if (ref.getSnippet() != null) {
                sb.append(ref.getSnippet()).append('\n');
            }
        }
        return sb.toString();
    }

    private static String toHalfWidthDigits(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c >= '０' && c <= '９') {
                sb.append((char) (c - '０' + '0'));
            } else if (c == '．') {
                sb.append('.');
            } else if (c == '，') {
                sb.append(',');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String normalizeToken(String token) {
        if (token == null) {
            return "";
        }
        String t = token;
        if (t.contains(".")) {
            t = t.replaceAll("0+$", "");
            t = t.replaceAll("\\.$", "");
        }
        return t;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String s = text.strip();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
