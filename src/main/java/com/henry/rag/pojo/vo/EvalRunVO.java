package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;
import java.util.List;

/**
 * 评估运行记录（列表不返回 results，详情返回）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvalRunVO {
    private Long id;
    private String status;
    private Integer total;
    private Integer progressCurrent;
    private Integer progressTotal;
    private Double sourceRecall;
    private Double contextPrecision;
    private Double faithfulness;
    private Double citationCoverage;
    private Double refusalAccuracy;
    private Double keywordHitRate;
    private Double avgLatencyMs;
    private String errorMessage;
    private String triggerSource;
    private Date createTime;
    private Date finishTime;
    private List<EvalCaseResultVO> results;
}
