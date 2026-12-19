package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个候选分片策略在同一文档上的评估得分（用于推荐对比展示）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChunkStrategyScoreVO {

    /** 策略枚举名 */
    private String strategy;

    /** 策略中文名 */
    private String strategyLabel;

    /** 综合评分（0 ~ 100，越高越适合该文档） */
    private Integer score;

    /** 是否为最终推荐策略 */
    private Boolean recommended;

    /** 按该策略默认参数切出的分片数 */
    private Integer chunkCount;

    /** 平均每片字符数 */
    private Integer avgChars;

    /** 结尾不在自然边界（句末/段落/行边界）的分片数 */
    private Integer brokenCount;

    /** 断句率（0 ~ 1） */
    private Double brokenRate;

    /** 标题被甩在片尾（与正文分离）的分片数 */
    private Integer orphanCount;

    /** 过短碎片（不足目标长度 1/4）的分片数 */
    private Integer fragmentCount;

    /** 一句话点评该策略的切分质量 */
    private String note;
}
