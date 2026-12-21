package com.henry.rag.rag;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 轻量 BM25 倒排索引（k1=1.5，b=0.75），用于知识库分片的关键词召回。
 *
 * <p>解决纯向量检索对「条款号、金额、型号、人名」等字面精确词不敏感的问题：
 * 关键词召回与向量召回各自排序后交给 RRF 融合，再由精排模型统一打分。</p>
 *
 * <p>索引只保存分片 id 与词项统计，不保存正文副本；正文由调用方按 id 取回。</p>
 */
public final class Bm25Index {

    public static final double DEFAULT_K1 = 1.5;
    public static final double DEFAULT_B = 0.75;

    /** 单条命中：文档 id、BM25 分数、命中的查询词项数 */
    public record Hit(String id, double score, int matchedTerms) {
    }

    private final List<String> ids;
    private final List<Integer> docLengths;
    private final Map<String, List<int[]>> postings;
    private final double avgDocLength;
    private final double k1;
    private final double b;

    private Bm25Index(List<String> ids, List<Integer> docLengths,
                      Map<String, List<int[]>> postings, double avgDocLength,
                      double k1, double b) {
        this.ids = ids;
        this.docLengths = docLengths;
        this.postings = postings;
        this.avgDocLength = avgDocLength;
        this.k1 = k1;
        this.b = b;
    }

    /**
     * 用知识库分片构建索引：文本经 IK 分词后统计词频。
     */
    public static Bm25Index build(List<Document> docs) {
        Map<String, List<String>> tokens = new LinkedHashMap<>();
        if (docs != null) {
            for (Document doc : docs) {
                if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                    continue;
                }
                String id = doc.getId() == null || doc.getId().isBlank()
                        ? "text:" + doc.getText().hashCode() : doc.getId();
                tokens.putIfAbsent(id, ChineseTokenizer.tokenize(doc.getText()));
            }
        }
        return fromTokens(tokens, DEFAULT_K1, DEFAULT_B);
    }

    /**
     * 直接从「文档 id → 词项列表」构建，便于单测与离线评估复用。
     */
    public static Bm25Index fromTokens(Map<String, List<String>> docTokens) {
        return fromTokens(docTokens, DEFAULT_K1, DEFAULT_B);
    }

    public static Bm25Index fromTokens(Map<String, List<String>> docTokens, double k1, double b) {
        List<String> ids = new ArrayList<>();
        List<Integer> lengths = new ArrayList<>();
        Map<String, List<int[]>> postings = new HashMap<>();
        long totalLength = 0;
        int docIndex = 0;
        if (docTokens != null) {
            for (Map.Entry<String, List<String>> entry : docTokens.entrySet()) {
                List<String> tokens = entry.getValue() == null ? List.of() : entry.getValue();
                String id = entry.getKey();
                ids.add(id);
                lengths.add(tokens.size());
                totalLength += tokens.size();
                Map<String, Integer> tf = new HashMap<>();
                for (String token : tokens) {
                    if (token != null && !token.isBlank()) {
                        tf.merge(token, 1, Integer::sum);
                    }
                }
                for (Map.Entry<String, Integer> t : tf.entrySet()) {
                    postings.computeIfAbsent(t.getKey(), key -> new ArrayList<>())
                            .add(new int[]{docIndex, t.getValue()});
                }
                docIndex++;
            }
        }
        double avg = ids.isEmpty() ? 0.0 : (double) totalLength / ids.size();
        return new Bm25Index(ids, lengths, postings, avg, k1, b);
    }

    public int size() {
        return ids.size();
    }

    /**
     * 检索关键词命中的分片，按 BM25 分数降序返回。
     *
     * @param query       用户问题（内部再做分词与停用词过滤）
     * @param topK        最多返回条数
     * @param minCoverage 查询词项命中比例下限：命中词项数 / 查询词项总数，低于该值视为无关查询
     */
    public List<Hit> search(String query, int topK, double minCoverage) {
        if (ids.isEmpty() || topK <= 0) {
            return List.of();
        }
        Set<String> queryTerms = new LinkedHashSet<>(ChineseTokenizer.tokenize(query));
        if (queryTerms.isEmpty()) {
            return List.of();
        }
        // 查询词覆盖率按原始问句词项计算：原始词或其同义词命中文档词表即视为覆盖，
        // 避免口语化提问（如「来晚了」→ 迟到）因字面不一致被覆盖率门槛拦掉
        Set<String> postingTerms = postings.keySet();
        int coveredQueryTerms = 0;
        for (String term : queryTerms) {
            if (SynonymExpander.anyMatches(postingTerms, term)) {
                coveredQueryTerms++;
            }
        }
        if (coveredQueryTerms == 0) {
            return List.of();
        }
        double coverage = (double) coveredQueryTerms / queryTerms.size();
        if (coverage < Math.max(0.0, minCoverage)) {
            return List.of();
        }
        // 命中词项 = 原始查询词 + 同义词扩展词（去重），只取倒排表中实际存在的词
        Set<String> matchedTerms = new LinkedHashSet<>();
        for (String term : queryTerms) {
            if (postingTerms.contains(term)) {
                matchedTerms.add(term);
            }
        }
        for (String synonym : SynonymExpander.expand(queryTerms)) {
            if (postingTerms.contains(synonym)) {
                matchedTerms.add(synonym);
            }
        }
        if (matchedTerms.isEmpty()) {
            return List.of();
        }
        List<String> matched = new ArrayList<>(matchedTerms);
        int n = ids.size();
        Map<Integer, Double> scores = new HashMap<>();
        Map<Integer, Integer> matchedCounts = new HashMap<>();
        for (String term : matched) {
            List<int[]> posting = postings.get(term);
            int df = posting.size();
            double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            for (int[] item : posting) {
                int docIdx = item[0];
                int tf = item[1];
                double dl = docLengths.get(docIdx);
                double denom = tf + k1 * (1 - b + b * (avgDocLength <= 0 ? 1.0 : dl / avgDocLength));
                double score = idf * (tf * (k1 + 1)) / denom;
                scores.merge(docIdx, score, Double::sum);
                matchedCounts.merge(docIdx, 1, Integer::sum);
            }
        }
        List<Hit> hits = new ArrayList<>(scores.size());
        for (Map.Entry<Integer, Double> entry : scores.entrySet()) {
            int docIdx = entry.getKey();
            hits.add(new Hit(ids.get(docIdx), entry.getValue(), matchedCounts.getOrDefault(docIdx, 0)));
        }
        hits.sort((a, c) -> {
            int cmp = Double.compare(c.score(), a.score());
            return cmp != 0 ? cmp : a.id().compareTo(c.id());
        });
        if (hits.size() > topK) {
            return new ArrayList<>(hits.subList(0, topK));
        }
        return Collections.unmodifiableList(hits);
    }
}
