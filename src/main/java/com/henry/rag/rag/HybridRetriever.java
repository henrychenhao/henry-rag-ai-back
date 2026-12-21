package com.henry.rag.rag;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 混合检索入口：向量候选 + 关键词候选 → RRF 融合，再由精排模型统一打分。
 *
 * <p>关键词候选与向量候选一样经过时效过滤（{@link DocLifecycleGuard}），
 * 并遵守调用方传入的文件范围；关键词检索异常时自动降级为纯向量结果。</p>
 */
@Slf4j
@Component
public class HybridRetriever {

    private final KeywordRetriever keywordRetriever;
    private final DocLifecycleGuard docLifecycleGuard;
    private final boolean enabled;
    private final int keywordTopK;
    private final double minCoverage;
    private final int rrfK;

    public HybridRetriever(KeywordRetriever keywordRetriever, DocLifecycleGuard docLifecycleGuard,
                           @Value("${kb.rag.hybrid.enabled:true}") boolean enabled,
                           @Value("${kb.rag.hybrid.keyword-top-k:8}") int keywordTopK,
                           @Value("${kb.rag.hybrid.min-coverage:0.5}") double minCoverage,
                           @Value("${kb.rag.hybrid.rrf-k:60}") int rrfK) {
        this.keywordRetriever = keywordRetriever;
        this.docLifecycleGuard = docLifecycleGuard;
        this.enabled = enabled;
        this.keywordTopK = keywordTopK > 0 ? keywordTopK : 8;
        this.minCoverage = Math.max(0.0, Math.min(1.0, minCoverage));
        this.rrfK = rrfK > 0 ? rrfK : HybridFusion.DEFAULT_RRF_K;
    }

    /**
     * 在已过滤的向量候选基础上补充关键词命中并融合。
     *
     * @param query      用户问题
     * @param scopeDocKeys 限定范围的逻辑文档 doc_key 集合（null 表示不限范围，空集合表示无授权范围）
     * @param vectorDocs 已通过时效与相关性过滤的向量候选
     * @return 融合后的候选列表；未启用或关键词无命中时原样返回向量候选
     */
    public List<Document> merge(String query, Set<String> scopeDocKeys, List<Document> vectorDocs) {
        List<Document> vectors = vectorDocs == null ? List.of() : vectorDocs;
        if (!enabled || query == null || query.isBlank()) {
            return vectors;
        }
        List<Document> keywords = List.of();
        try {
            keywords = docLifecycleGuard.keepActive(
                    keywordRetriever.search(query, scopeDocKeys, keywordTopK, minCoverage));
        } catch (Exception e) {
            log.warn("关键词检索失败，仅使用向量结果: {}", e.getMessage());
        }
        if (keywords.isEmpty()) {
            return vectors;
        }
        List<Document> fused = HybridFusion.fuse(vectors, keywords, rrfK);
        log.debug("混合检索融合：向量 {} 条 + 关键词 {} 条 → 去重后 {} 条",
                vectors.size(), keywords.size(), fused.size());
        return fused;
    }

    /**
     * 写穿：新分片入库后同步写入全文检索集合（失败仅告警，由后台差异同步兜底）。
     */
    public void onChunksAdded(List<Document> docs) {
        try {
            keywordRetriever.indexChunks(docs);
        } catch (Exception e) {
            log.warn("关键词全文索引写入异常: {}", e.getMessage());
        }
    }

    /**
     * 写穿：分片删除（入库回滚 / 版本替换 / 彻底删除）后同步清理全文索引。
     */
    public void onChunksRemoved(List<String> ids) {
        try {
            keywordRetriever.removeChunks(ids);
        } catch (Exception e) {
            log.warn("关键词全文索引删除异常: {}", e.getMessage());
        }
    }

    /**
     * 触发关键词全文索引与向量集合的差异同步（保留兼容；正常入库/删除已写穿）。
     */
    public void invalidate() {
        try {
            keywordRetriever.invalidate();
        } catch (Exception ignore) {
            // 同步失败不影响主流程，下次写入或启动时会再次同步
        }
    }
}
