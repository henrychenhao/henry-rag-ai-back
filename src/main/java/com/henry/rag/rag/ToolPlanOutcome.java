package com.henry.rag.rag;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * Tool Calling 兜底规划与执行结果
 */
@Data
@AllArgsConstructor
public class ToolPlanOutcome {
    /** 每次工具调用的轨迹（按执行顺序） */
    private List<ToolCallTrace> traces;
    /** 拼好的工具结果上下文（供最终回答生成使用） */
    private String combinedContext;
    /** 模型未调用工具时直接给出的文本（可能为空） */
    private String directAnswer;
    /** 工具执行过程中产生的来源引用（分片级原文片段 / 结构化表来源） */
    private List<SourceReference> references;

    public boolean hasResults() {
        return traces != null && !traces.isEmpty();
    }
}
