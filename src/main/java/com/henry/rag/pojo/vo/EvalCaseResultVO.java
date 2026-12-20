package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 评估运行中的单题结果
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvalCaseResultVO {
    private Long caseId;
    private String question;
    private String category;
    private boolean unanswerable;
    private List<String> expectedFiles;
    private List<String> expectedKeywords;
    /** 路由模式 */
    private String mode;
    /** 实际召回的来源文件名 */
    private List<String> sources;
    /** 引用分片数 */
    private Integer referenceCount;
    /** 来源召回率（期望来源被召回的占比），无期望来源时为 null */
    private Double recall;
    /** 上下文精度（引用分片中属于期望来源的占比），无期望来源时为 null */
    private Double precision;
    /** 答案要点命中率，无期望关键词或拒答题时为 null */
    private Double keywordHitRate;
    /** 拒答判定是否正确 */
    private Boolean refusalCorrect;
    /** 是否为拒答 */
    private Boolean refused;
    /** 生成后校验状态 PASS / WARN / SKIPPED */
    private String groundingStatus;
    /** 生成后校验问题数 */
    private Integer groundingIssues;
    /** 回答耗时（毫秒） */
    private Long latencyMs;
    /** 回答摘要 */
    private String answerPreview;
    /** 执行异常说明 */
    private String error;
}
