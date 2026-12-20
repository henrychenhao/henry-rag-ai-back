package com.henry.rag.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 回答生成后校验结果（随 SSE {@code grounding} 事件下发，并随消息 meta 持久化）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroundingResult {

    public static final String STATUS_PASS = "PASS";
    public static final String STATUS_WARN = "WARN";
    public static final String STATUS_SKIPPED = "SKIPPED";

    /** 校验开关是否开启 */
    private boolean enabled;
    /** 是否完成了大模型语义核查（调用失败时为 false） */
    private boolean llmChecked;
    /** PASS / WARN / SKIPPED */
    private String status;
    /** 面向用户的一句话结论 */
    private String summary;
    /** 数字不一致数量 */
    private int numericIssueCount;
    /** 未标注引用的结论句数量 */
    private int uncitedIssueCount;
    /** 缺少资料支撑的结论数量 */
    private int claimIssueCount;
    /** 具体问题列表 */
    private List<GroundingIssue> issues;

    public static GroundingResult skipped() {
        return GroundingResult.builder()
                .enabled(false)
                .llmChecked(false)
                .status(STATUS_SKIPPED)
                .summary("")
                .issues(List.of())
                .build();
    }
}
