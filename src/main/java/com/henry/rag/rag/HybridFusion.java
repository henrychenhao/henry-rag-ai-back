package com.henry.rag.rag;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 向量召回与关键词召回的 RRF（Reciprocal Rank Fusion）融合。
 *
 * <p>两路检索分数体系不同（余弦相似度与 BM25 不可直接比较），按排名融合更稳健：
 * {@code score = Σ 1 / (k + rank)}，同一分片同时被两路命中时排名贡献相加。</p>
 */
public final class HybridFusion {

    public static final int DEFAULT_RRF_K = 60;

    private HybridFusion() {
    }

    public static List<Document> fuse(List<Document> vectorDocs, List<Document> keywordDocs, int rrfK) {
        int k = rrfK > 0 ? rrfK : DEFAULT_RRF_K;
        Map<String, Double> rrfScores = new HashMap<>();
        Map<String, Document> baseDocs = new LinkedHashMap<>();
        Map<String, Set<String>> sources = new HashMap<>();
        Map<String, Double> bm25Scores = new HashMap<>();

        int rank = 1;
        if (vectorDocs != null) {
            for (Document doc : vectorDocs) {
                if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                    continue;
                }
                String key = docKey(doc);
                rrfScores.merge(key, 1.0 / (k + rank), Double::sum);
                sources.computeIfAbsent(key, x -> new HashSet<>()).add("vector");
                Document existing = baseDocs.get(key);
                if (existing == null || (existing.getScore() == null && doc.getScore() != null)) {
                    baseDocs.put(key, doc);
                }
                rank++;
            }
        }
        rank = 1;
        if (keywordDocs != null) {
            for (Document doc : keywordDocs) {
                if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                    continue;
                }
                String key = docKey(doc);
                rrfScores.merge(key, 1.0 / (k + rank), Double::sum);
                sources.computeIfAbsent(key, x -> new HashSet<>()).add("keyword");
                baseDocs.putIfAbsent(key, doc);
                Object bm25 = doc.getMetadata() == null ? null : doc.getMetadata().get("bm25Score");
                if (bm25 instanceof Number n) {
                    bm25Scores.put(key, n.doubleValue());
                }
                rank++;
            }
        }
        if (baseDocs.isEmpty()) {
            return List.of();
        }

        List<String> keys = new ArrayList<>(baseDocs.keySet());
        keys.sort(Comparator
                .comparing((String key) -> rrfScores.getOrDefault(key, 0.0)).reversed()
                .thenComparing(key -> {
                    Double score = baseDocs.get(key).getScore();
                    return score == null ? 0.0 : score;
                }, Comparator.reverseOrder()));

        List<Document> fused = new ArrayList<>(keys.size());
        for (String key : keys) {
            Document base = baseDocs.get(key);
            Map<String, Object> metadata = base.getMetadata() == null
                    ? new HashMap<>() : new HashMap<>(base.getMetadata());
            Set<String> src = sources.getOrDefault(key, Set.of("vector"));
            String retrievalSource = src.size() > 1 ? "hybrid" : (src.contains("keyword") ? "keyword" : "vector");
            metadata.put("retrievalSource", retrievalSource);
            Double bm25 = bm25Scores.get(key);
            if (bm25 != null) {
                metadata.put("bm25Score", bm25);
            }
            metadata.put("rrfScore", rrfScores.getOrDefault(key, 0.0));
            fused.add(Document.builder()
                    .id(base.getId())
                    .text(base.getText())
                    .metadata(metadata)
                    .score(base.getScore())
                    .build());
        }
        return fused;
    }

    private static String docKey(Document doc) {
        if (doc.getId() != null && !doc.getId().isBlank()) {
            return doc.getId();
        }
        return "text:" + doc.getText().hashCode();
    }
}
