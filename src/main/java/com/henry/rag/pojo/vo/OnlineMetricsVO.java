package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 线上问答质量指标（按最近 N 天统计）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OnlineMetricsVO {
    private Integer days;
    /** 问答总次数 */
    private long total;
    /** 有效回答次数（非拒答） */
    private long answeredCount;
    /** 拒答次数 */
    private long refusedCount;
    /** 有效回答中无 [n] 引用的次数 */
    private long uncitedCount;
    /** 无引用回答率 = uncitedCount / answeredCount */
    private double uncitedRate;
    /** 拒答率 = refusedCount / total */
    private double refusalRate;
    /** 回答校验通过次数 */
    private long groundingPassCount;
    /** 回答校验告警次数 */
    private long groundingWarnCount;
    /** 校验告警率 = groundingWarnCount / (pass + warn) */
    private double groundingWarnRate;
    /** 收到反馈的次数 */
    private long feedbackCount;
    private long upCount;
    private long downCount;
    /** 点赞率 = upCount / feedbackCount */
    private double upRate;
    /** 平均问答耗时（毫秒） */
    private double avgLatencyMs;
    /** 各路由模式调用次数 */
    private Map<String, Long> modeCounts;
}
