package com.henry.rag.chunking;

import lombok.Data;

/**
 * 分片参数（前端表单 / 上传接口 / 预览接口共用）。
 *
 * <p>未传 strategy 时保持历史行为，即 DEFAULT_TOKEN + TokenTextSplitter 默认参数。</p>
 */
@Data
public class ChunkingOptions {

    /** 智能推荐标记：由服务端根据文档内容自动评估并选择最优策略与参数 */
    public static final String AUTO = "AUTO";

    /** 分片策略枚举名，缺省为 DEFAULT_TOKEN；传 AUTO 表示智能推荐 */
    private String strategy;

    /** 分片长度：DEFAULT_TOKEN 策略为 Token 数，其余策略为字符数 */
    private Integer chunkSize;

    /** 相邻分片重叠长度（字符数），仅部分策略支持 */
    private Integer chunkOverlap;

    /** 是否请求智能推荐（strategy=AUTO） */
    public boolean isAuto() {
        return strategy != null && AUTO.equalsIgnoreCase(strategy.trim());
    }

    public ChunkingStrategy strategyEnum() {
        if (strategy == null || strategy.isBlank()) {
            return ChunkingStrategy.DEFAULT_TOKEN;
        }
        try {
            return ChunkingStrategy.valueOf(strategy.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的分片策略: " + strategy);
        }
    }

    public int sizeValue() {
        ChunkingStrategy s = strategyEnum();
        int size = chunkSize == null ? s.getDefaultChunkSize() : chunkSize;
        int min = s == ChunkingStrategy.DEFAULT_TOKEN ? 50 : 100;
        if (size < min || size > 8000) {
            throw new IllegalArgumentException("分片长度需在 " + min + " ~ 8000 之间");
        }
        return size;
    }

    public int overlapValue() {
        ChunkingStrategy s = strategyEnum();
        int size = sizeValue();
        if (!s.isSupportOverlap()) {
            return 0;
        }
        int overlap = chunkOverlap == null ? s.getDefaultChunkOverlap() : chunkOverlap;
        if (overlap < 0) {
            throw new IllegalArgumentException("分片重叠长度不能为负数");
        }
        int maxOverlap = size / 2;
        if (overlap > maxOverlap) {
            throw new IllegalArgumentException("分片重叠长度不能超过分片长度的 50%（当前最多 " + maxOverlap + "）");
        }
        return overlap;
    }

    public void validate() {
        strategyEnum();
        sizeValue();
        overlapValue();
    }
}
