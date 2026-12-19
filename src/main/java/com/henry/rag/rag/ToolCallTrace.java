package com.henry.rag.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 单次工具调用轨迹（随 SSE meta 下发给前端展示）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ToolCallTrace {
    /** 工具名：queryStructuredData / searchKnowledgeBase */
    private String name;
    /** 工具中文名 */
    private String label;
    /** 模型传入的工具参数 */
    private String args;
    /** 是否执行成功 */
    private Boolean success;
    /** 结构化查询生成的 SQL */
    private String sql;
    /** SQL 命中行数 */
    private Integer rowCount;
    /** 结构化查询命中的表展示名 */
    private List<String> tables;
    /** 知识库检索召回分片数 */
    private Integer retrievedCount;
    /** 知识库检索召回来源文件 */
    private List<String> sources;
    /** 失败原因 */
    private String error;
}
