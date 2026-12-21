package com.henry.rag.rag;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 关键词全文检索的查询文本构造与词项覆盖率计算。
 *
 * <p>检索由 Milvus 全文检索集合（服务端中文分析器 + BM25 函数）完成，查询侧仍需复用
 * 本地 IK 分词与 {@link SynonymExpander} 同义词扩展：</p>
 * <ul>
 *   <li>{@link #buildQueryText(String)}：把原问句分词结果与同义词扩展词拼成查询文本送入全文检索，
 *       让「来晚 / 迟到」「扣钱 / 罚款」这类字面不同的同义表达也能命中；</li>
 *   <li>{@link #coverage(List, String)}：按原问句词项统计返回分片对其的覆盖比例，
 *       用于过滤只凭个别虚词/常见词命中的低相关分片。</li>
 * </ul>
 */
public final class KeywordTextBuilder {

    private KeywordTextBuilder() {
    }

    /** 问句的有效词项（IK 分词 + 停用词过滤，去重保序） */
    public static List<String> queryTerms(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        return new ArrayList<>(new LinkedHashSet<>(ChineseTokenizer.tokenize(query)));
    }

    /**
     * 仅保留「原子词」同义词（2 字词）参与服务端全文检索的扩展。
     *
     * <p>服务端中文分析器会把多字复合同义词再切分成更短的通用词（例如「方案图」被切成
     * 「方案 + 图」，「图纸文件」切成「图纸 + 文件」），这些通用子词会在无关文档里大量命中，
     * 把噪声分片带进关键词召回；因此查询侧只扩展不会被二次切碎的 2 字同义词
     * （罚款 / 扣钱 / 辞退 / 开除 / 游戏 / 图纸 等），复合词交由问句本身分词命中。</p>
     */
    static boolean expandableSynonym(String synonym) {
        return synonym != null && synonym.length() == 2;
    }

    /**
     * 构造送入全文检索的查询文本：问句词项 + 原子同义词扩展词，以空格分隔。
     */
    public static String buildQueryText(String query) {
        List<String> terms = queryTerms(query);
        if (terms.isEmpty()) {
            return query == null ? "" : query.strip();
        }
        Set<String> all = new LinkedHashSet<>(terms);
        for (String synonym : SynonymExpander.expand(terms)) {
            if (expandableSynonym(synonym)) {
                all.add(synonym);
            }
        }
        return String.join(" ", all);
    }

    /** 覆盖率：命中词项数 / 问句词项总数 */
    public record Coverage(double ratio, int matched, int total) {
        public boolean meets(double minCoverage) {
            return matched > 0 && total > 0 && ratio >= Math.max(0.0, minCoverage);
        }
    }

    /**
     * 问句词项对「词表」的覆盖率（关键词链路的总闸）：与旧内存 BM25 的语义一致——
     * 判断问句里的有效词项有多少能在知识库词表中找到（含同义词），覆盖率过低说明问句主题
     * 与知识库字面词项基本不相交，关键词召回只会带来噪声，直接跳过关键词链路。
     *
     * @param queryTerms 问句词项
     * @param vocabulary 词表（由关键词检索命中分片的并集词项近似，或任意文档词项集合）
     */
    public static Coverage vocabularyCoverage(List<String> queryTerms, Collection<String> vocabulary) {
        if (queryTerms == null || queryTerms.isEmpty()) {
            return new Coverage(0.0, 0, 0);
        }
        Set<String> uniqueTerms = new LinkedHashSet<>(queryTerms);
        Set<String> vocab = vocabulary == null ? Set.of() : new HashSet<>(vocabulary);
        int matched = 0;
        for (String term : uniqueTerms) {
            if (SynonymExpander.anyMatches(vocab, term)) {
                matched++;
            }
        }
        int total = uniqueTerms.size();
        return new Coverage((double) matched / total, matched, total);
    }

    /**
     * 计算单个分片文本对问句词项的覆盖率：某个问句词项本身或其同义词出现在分片分词中即视为命中。
     * 主要用于记录分片命中了多少个问句词项（bm25MatchedTerms）。
     */
    public static Coverage coverage(List<String> queryTerms, String docText) {
        if (queryTerms == null || queryTerms.isEmpty()) {
            return new Coverage(0.0, 0, 0);
        }
        Set<String> uniqueTerms = new LinkedHashSet<>(queryTerms);
        Set<String> docTokens = docText == null || docText.isBlank()
                ? Set.of() : new HashSet<>(ChineseTokenizer.tokenize(docText));
        int matched = 0;
        for (String term : uniqueTerms) {
            if (SynonymExpander.anyMatches(docTokens, term)) {
                matched++;
            }
        }
        int total = uniqueTerms.size();
        return new Coverage((double) matched / total, matched, total);
    }
}
