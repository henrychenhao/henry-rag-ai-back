package com.henry.rag.rag;

import org.wltea.analyzer.core.IKSegmenter;
import org.wltea.analyzer.core.Lexeme;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 检索用中文分词（IK 智能分词 + 轻量停用词过滤）。
 *
 * <p>BM25 依赖词项精确匹配，问句中的「多少 / 怎么 / 请问」等虚词不携带主题信息，
 * 过滤后可以提高关键词召回精度；同名词与英文统一转小写，保证大小写不敏感。</p>
 */
public final class ChineseTokenizer {

    /** 问句与常见虚词：不参与 BM25 打分，避免只凭虚词命中无关分片 */
    private static final Set<String> STOP_WORDS = Set.of(
            "的", "了", "和", "与", "及", "或", "是", "在", "有", "对", "就", "都", "而", "被", "把", "为",
            "吗", "呢", "啊", "吧", "呀", "哦", "嗯", "之", "其", "也", "我", "你", "他", "她", "它",
            "我们", "你们", "他们", "这", "那", "这个", "那个", "这些", "那些",
            "请问", "请", "一下", "多少", "几", "怎么", "怎样", "如何", "什么", "为什么", "哪些",
            "哪个", "哪里", "是否", "可以", "能否", "能不能", "是不是", "有没有", "要不要",
            "告诉", "关于", "以及", "还有", "如果", "那么", "但是", "因为", "所以", "一个", "一些"
    );

    private static final Pattern NOISE = Pattern.compile("[\\p{P}\\p{S}\\s]+");

    private ChineseTokenizer() {
    }

    /**
     * 把文本切分为检索词项；空白或解析失败返回空列表，不抛异常。
     */
    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        try {
            IKSegmenter segmenter = new IKSegmenter(new StringReader(text), true);
            Lexeme lexeme;
            while ((lexeme = segmenter.next()) != null) {
                String normalized = normalize(lexeme.getLexemeText());
                if (normalized.isEmpty() || STOP_WORDS.contains(normalized)) {
                    continue;
                }
                tokens.add(normalized);
            }
        } catch (Exception e) {
            return List.of();
        }
        return tokens;
    }

    static String normalize(String word) {
        if (word == null) {
            return "";
        }
        String w = word.strip().toLowerCase(Locale.ROOT);
        if (w.isEmpty()) {
            return "";
        }
        if (NOISE.matcher(w).replaceAll("").isEmpty()) {
            return "";
        }
        return w;
    }
}
