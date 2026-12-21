package com.henry.rag.rag;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量召回结果的相关性过滤。
 *
 * <p>解决「问考勤却召回分班表」这类噪声来源问题：向量检索为了避免漏召回通常会取 Top-20，
 * 但低分分片（例如 0.15 左右）与问题毫无关系，直接放进上下文和来源列表会污染回答与溯源展示。
 * 这里用三道闸筛掉噪声：</p>
 * <ol>
 *   <li><b>绝对阈值</b>：低分（{@link #MIN_ABS_SCORE} 以下）一律视为无关，宁可回答未找到也不硬凑来源；</li>
 *   <li><b>相对阈值</b>：低于本轮最高分 {@link #RELATIVE_RATIO} 的分片视为长尾噪声
 *       （如最高 0.58、无关分片 0.15~0.16，会被 0.55 倍阈值挡掉）；</li>
 *   <li><b>数量上限</b>：最多保留 {@link #MAX_RESULTS} 条，避免低相关分片挤占上下文预算。</li>
 * </ol>
 * <p>没有分数信息的历史数据（score 为空）不做阈值判断，仅按数量上限截断。</p>
 */
public final class RelevanceFilter {

    /** 绝对相关度下限：低于该值的分片不进入上下文与来源列表 */
    public static final double MIN_ABS_SCORE = 0.20;
    /** 相对相关度系数：低于本轮最高分该比例的分片视为噪声 */
    public static final double RELATIVE_RATIO = 0.55;
    /** 单次检索最多保留的相关分片数 */
    public static final int MAX_RESULTS = 8;

    /**
     * 精排后的相对相关度系数：精排分（交叉编码器打分）与向量分尺度不同，
     * 不再套用向量分的绝对下限，只保留不低于本轮最高精排分该比例的分片。
     */
    public static final double RERANK_RELATIVE_RATIO = 0.5;
    /**
     * 低置信收紧系数：精排最高分较低时，0.5 倍的相对阈值会放进「刚过一半分」的噪声分片，
     * 改为要求候选达到最高分的这一比例（如最高 0.166、噪声 0.102 时收紧到 0.125 即可挡掉）。
     */
    public static final double RERANK_LOW_CONFIDENCE_RATIO = 0.75;
    /**
     * 低置信收紧的分数上限：仅当最高分低于 {@code 该值 / 0.75 ≈ 0.16} 时收紧系数生效；
     * 同时把绝对下限封顶在该值，避免最高分很高时把正常多来源候选误裁。
     */
    public static final double RERANK_LOW_CONFIDENCE_CAP = 0.12;
    /** 精排后最多保留的分片数（与精排 top-n 对齐） */
    public static final int RERANK_MAX_RESULTS = 10;

    private RelevanceFilter() {
    }

    /**
     * 精排后的相关性裁剪：优先按精排分数（metadata 中的 rerankScore）做相对阈值过滤，
     * 精排未生效（无精排分数，例如关闭或降级）时回退到向量分过滤 {@link #filter(List)}。
     */
    public static List<Document> filterAfterRerank(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return new ArrayList<>();
        }
        boolean hasRerankScore = false;
        for (Document doc : docs) {
            if (rerankScore(doc) != null) {
                hasRerankScore = true;
                break;
            }
        }
        if (!hasRerankScore) {
            return filter(docs);
        }
        List<Document> candidates = new ArrayList<>();
        double topScore = 0;
        for (Document doc : docs) {
            if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                continue;
            }
            candidates.add(doc);
            Double score = rerankScore(doc);
            if (score != null && score > topScore) {
                topScore = score;
            }
        }
        if (candidates.isEmpty()) {
            return candidates;
        }
        // 相对阈值 + 低置信收紧：top*0.5 与 min(0.12, top*0.75) 取大者。
        // 高分（top≥0.24）时等价于原 0.5 倍阈值；低分（如 top=0.19）时门槛抬高到 0.12，
        // 挡掉精排分仅 0.09~0.11 的跨主题噪声分片。
        double cutoff = Math.max(topScore * RERANK_RELATIVE_RATIO,
                Math.min(RERANK_LOW_CONFIDENCE_CAP, topScore * RERANK_LOW_CONFIDENCE_RATIO));
        List<Document> kept = new ArrayList<>();
        for (Document doc : candidates) {
            Double score = rerankScore(doc);
            if (score != null && score < cutoff) {
                continue;
            }
            kept.add(doc);
            if (kept.size() >= RERANK_MAX_RESULTS) {
                break;
            }
        }
        return kept;
    }

    private static Double rerankScore(Document doc) {
        if (doc == null || doc.getMetadata() == null) {
            return null;
        }
        Object value = doc.getMetadata().get(DocumentReranker.METADATA_RERANK_SCORE);
        return value instanceof Number n ? n.doubleValue() : null;
    }

    public static List<Document> filter(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return new ArrayList<>();
        }
        List<Document> candidates = new ArrayList<>();
        double topScore = 0;
        for (Document doc : docs) {
            if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                continue;
            }
            candidates.add(doc);
            Double score = doc.getScore();
            if (score != null && score > topScore) {
                topScore = score;
            }
        }
        if (candidates.isEmpty()) {
            return candidates;
        }
        if (topScore <= 0) {
            // 无分数信息时不做相关性判断，仅限制数量
            return new ArrayList<>(candidates.subList(0, Math.min(MAX_RESULTS, candidates.size())));
        }
        double cutoff = Math.max(MIN_ABS_SCORE, topScore * RELATIVE_RATIO);
        List<Document> kept = new ArrayList<>();
        for (Document doc : candidates) {
            Double score = doc.getScore();
            if (score != null && score < cutoff) {
                continue;
            }
            kept.add(doc);
            if (kept.size() >= MAX_RESULTS) {
                break;
            }
        }
        return kept;
    }
}
