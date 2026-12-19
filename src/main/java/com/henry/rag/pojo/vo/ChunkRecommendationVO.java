package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 分片策略智能推荐结果：推荐策略 + 理由 + 各候选策略评分对比。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChunkRecommendationVO {

    /** 推荐策略枚举名 */
    private String strategy;

    /** 推荐策略中文名 */
    private String strategyLabel;

    /** 推荐策略说明 */
    private String strategyDescription;

    /** 推荐的分片长度（该策略默认值） */
    private Integer chunkSize;

    /** 推荐的分片重叠长度 */
    private Integer chunkOverlap;

    /** 长度单位：字符 / Token */
    private String sizeUnit;

    /** 推荐策略综合评分 0 ~ 100 */
    private Integer score;

    /** 一句话推荐理由 */
    private String reason;

    /** 2 ~ 3 条推荐依据 */
    private List<String> highlights;

    /** 全部候选策略的评分对比（按得分降序） */
    private List<ChunkStrategyScoreVO> candidates;

    /** 推荐计算耗时（毫秒） */
    private Long elapsedMs;
}
