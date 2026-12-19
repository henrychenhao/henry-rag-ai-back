package com.henry.rag.pojo.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 分片效果预览结果
 */
@Data
@Builder
public class ChunkPreviewVO {

    /** 实际生效的策略枚举名 */
    private String strategy;

    /** 策略中文名 */
    private String strategyLabel;

    /** 策略说明 */
    private String strategyDescription;

    /** 生效的分片长度（Token 或字符） */
    private Integer chunkSize;

    /** 生效的分片重叠长度（字符） */
    private Integer chunkOverlap;

    /** 分片长度单位：Token / 字符 */
    private String sizeUnit;

    /** 原文总字符数 */
    private Integer totalChars;

    /** 分片总数 */
    private Integer chunkCount;

    /** 本次返回的分片数量（可能因展示上限被截断） */
    private Integer returnedCount;

    /** 是否只返回了前部分分片 */
    private Boolean truncated;

    private Integer avgChars;

    private Integer minChars;

    private Integer maxChars;

    /** 切分耗时（毫秒） */
    private Long elapsedMs;

    /** 是否由智能推荐自动选择的策略 */
    private Boolean auto;

    /** 智能推荐结果（仅 strategy=AUTO 时返回） */
    private ChunkRecommendationVO recommendation;

    private List<ChunkItemVO> chunks;
}
