package com.henry.rag.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 原文件定位工具：在原始文档文本（或 PDF 按页抽取的文本）中查找分片文本所在位置。
 *
 * <p>分片文本与原文之间往往存在空白、换行、全角空格差异，因此统一做轻量归一化
 * （折叠连续空白、去除零宽字符），并维护归一化文本与原文字符下标的映射，
 * 定位结果返回原文中的 {@code [start, end)} 区间，供前端高亮。</p>
 */
public final class SourceLocator {

    /** 长片段回退匹配时依次尝试的前缀长度（越长越精确） */
    private static final int[] FALLBACK_PREFIX_LENGTHS = {400, 200, 100, 50, 24};
    /** 分片切分时附加的行内标记，如花名册感知改写加的「[一（1）班] 」 */
    private static final Pattern INLINE_MARKER = Pattern.compile("\\[[^\\[\\]\\n]{1,24}]\\s*");
    /** 分片索引前缀，如「【文档：xx｜章节：A > B】」，只用于检索、不属于原文内容 */
    private static final Pattern SECTION_PREFIX = Pattern.compile("^\\s*【[^【】\\n]{1,200}】\\s*");
    /** 模糊匹配时每条片段最多参与投票的 token 数 */
    private static final int MAX_TOKENS = 80;
    /** 模糊匹配时片段需要的 token 命中页内文本比例 */
    private static final double FUZZY_HIT_RATIO = 0.3;

    private SourceLocator() {
    }

    /**
     * 原文区间（左闭右开）。
     */
    public record Span(int start, int end) {
    }

    /**
     * 归一化文本及其每个字符在原文字符串中的下标。
     */
    public record NormalizedText(String text, int[] originalIndex) {
    }

    /**
     * 归一化：全角空格与不换行空格转普通空格、去除零宽字符、连续空白折叠为单个空格、去除首尾空白。
     */
    public static String normalize(String raw) {
        return normalizeWithMap(raw).text();
    }

    /**
     * 归一化并记录归一化字符 → 原文下标映射，用于把匹配位置换算回原文偏移。
     */
    public static NormalizedText normalizeWithMap(String raw) {
        if (raw == null || raw.isEmpty()) {
            return new NormalizedText("", new int[0]);
        }
        StringBuilder sb = new StringBuilder(raw.length());
        int[] map = new int[raw.length()];
        int count = 0;
        boolean pendingSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00A0' || c == '\u3000') {
                c = ' ';
            }
            if (c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF') {
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (count > 0) {
                    pendingSpace = true;
                }
                continue;
            }
            if (pendingSpace) {
                map[count] = i;
                sb.append(' ');
                count++;
                pendingSpace = false;
            }
            map[count] = i;
            sb.append(c);
            count++;
        }
        return new NormalizedText(sb.toString(), Arrays.copyOf(map, count));
    }

    /**
     * 在原文中定位片段文本，返回原文下标区间；找不到返回 {@code null}。
     *
     * <p>先尝试完整片段，失败时按逐渐缩短的前缀重试，以兼容分片截断（末尾省略号）
     * 或分片与原文轻微差异的场景。</p>
     */
    public static Span locate(String rawText, String needle) {
        if (rawText == null || rawText.isBlank() || needle == null || needle.isBlank()) {
            return null;
        }
        NormalizedText haystack = normalizeWithMap(rawText);
        if (haystack.text().isEmpty()) {
            return null;
        }
        for (String variant : needleVariants(needle)) {
            for (String prefix : candidatePrefixes(variant)) {
                int pos = haystack.text().indexOf(prefix);
                if (pos >= 0) {
                    int endNorm = pos + prefix.length() - 1;
                    int origStart = haystack.originalIndex()[pos];
                    int origEnd = haystack.originalIndex()[endNorm] + 1;
                    return new Span(origStart, origEnd);
                }
            }
        }
        return null;
    }

    /**
     * 在按页抽取的文本中定位片段，返回首个命中的页码（从 1 开始）；找不到返回 -1。
     *
     * <p>先按归一化后的完整片段/前缀精确匹配；若版面差异（多列排版、附加标记等）
     * 导致连续文本无法命中，再按片段拆分出的关键词在各页投票，取命中最多的一页。</p>
     */
    public static int locatePage(List<String> pageTexts, String needle) {
        if (pageTexts == null || pageTexts.isEmpty() || needle == null || needle.isBlank()) {
            return -1;
        }
        List<String> normalizedPages = new ArrayList<>(pageTexts.size());
        for (String page : pageTexts) {
            normalizedPages.add(normalize(page));
        }
        for (String variant : needleVariants(needle)) {
            List<String> prefixes = candidatePrefixes(variant);
            for (String prefix : prefixes) {
                for (int i = 0; i < normalizedPages.size(); i++) {
                    if (normalizedPages.get(i).contains(prefix)) {
                        return i + 1;
                    }
                }
            }
        }
        return fuzzyMatchPage(normalizedPages, needle);
    }

    /**
     * 关键词投票兜底：把片段拆成若干 token，统计每页命中的 token 数，取命中最多且达到阈值的一页。
     */
    private static int fuzzyMatchPage(List<String> normalizedPages, String needle) {
        List<String> tokens = extractTokens(needle);
        if (tokens.isEmpty()) {
            return -1;
        }
        int bestPage = -1;
        int bestHits = 0;
        for (int i = 0; i < normalizedPages.size(); i++) {
            String page = normalizedPages.get(i);
            int hits = 0;
            for (String token : tokens) {
                if (page.contains(token)) {
                    hits++;
                }
            }
            if (hits > bestHits) {
                bestHits = hits;
                bestPage = i + 1;
            }
        }
        int threshold = tokens.size() == 1 ? 1 : Math.max(2, (int) Math.ceil(tokens.size() * FUZZY_HIT_RATIO));
        return bestHits >= threshold ? bestPage : -1;
    }

    /**
     * 把片段拆成用于投票的 token：先去行内标记，再按空白与标点切分，过滤单字与纯数字/脱敏串。
     */
    static List<String> extractTokens(String needle) {
        List<String> tokens = new ArrayList<>();
        if (needle == null) {
            return tokens;
        }
        String cleaned = stripInlineMarkers(needle);
        Set<String> seen = new HashSet<>();
        for (String part : cleaned.split("[\\s,，。;；、|/\\\\]+")) {
            String token = part.strip();
            if (token.length() < 2) {
                continue;
            }
            if (token.matches("[0-9*Xx\\-]+")) {
                continue;
            }
            if (token.length() > 30) {
                token = token.substring(0, 30);
            }
            if (seen.add(token)) {
                tokens.add(token);
            }
            if (tokens.size() >= MAX_TOKENS) {
                break;
            }
        }
        return tokens;
    }

    /**
     * 判断归一化后的文本是否包含片段（跨页兜底使用）。
     */
    public static boolean contains(String rawText, String needle) {
        if (rawText == null || rawText.isBlank() || needle == null || needle.isBlank()) {
            return false;
        }
        String haystack = normalize(rawText);
        for (String variant : needleVariants(needle)) {
            for (String prefix : candidatePrefixes(variant)) {
                if (haystack.contains(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 去掉分片切分阶段附加的行内标记（如「[一（1）班] 」），得到更接近原文的文本。
     */
    public static String stripInlineMarkers(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String withoutPrefix = SECTION_PREFIX.matcher(text).replaceFirst("");
        return INLINE_MARKER.matcher(withoutPrefix).replaceAll(" ").strip();
    }

    /**
     * 生成用于匹配的片段变体：原文片段 + 去除行内标记后的片段。
     */
    static List<String> needleVariants(String needle) {
        List<String> variants = new ArrayList<>();
        if (needle == null || needle.isBlank()) {
            return variants;
        }
        variants.add(needle);
        String cleaned = stripInlineMarkers(needle);
        if (!cleaned.isBlank() && !cleaned.equals(needle)) {
            variants.add(cleaned);
        }
        return variants;
    }

    /**
     * 生成候选匹配前缀：归一化片段本身（去掉截断省略号）+ 逐级缩短的前缀。
     */
    static List<String> candidatePrefixes(String needle) {
        List<String> prefixes = new ArrayList<>();
        if (needle == null) {
            return prefixes;
        }
        String normalized = normalize(needle);
        while (normalized.endsWith("…") || normalized.endsWith("...")) {
            normalized = normalized.endsWith("...")
                    ? normalized.substring(0, normalized.length() - 3)
                    : normalized.substring(0, normalized.length() - 1);
            normalized = normalized.stripTrailing();
        }
        if (normalized.isEmpty()) {
            return prefixes;
        }
        prefixes.add(normalized);
        for (int len : FALLBACK_PREFIX_LENGTHS) {
            if (normalized.length() > len) {
                prefixes.add(normalized.substring(0, len).stripTrailing());
            }
        }
        return prefixes;
    }
}
