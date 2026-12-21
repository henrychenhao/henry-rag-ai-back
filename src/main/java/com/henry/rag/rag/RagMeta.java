package com.henry.rag.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 随 SSE meta 事件下发给前端的路由与执行信息
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagMeta {
    /** 模式编码：vector / scoped_vector / structured_sql / map_reduce / tool_calling */
    private String mode;
    /** 模式中文名 */
    private String modeLabel;
    /** 路由原因 */
    private String reason;
    /** selected / auto / all */
    private String scopeSource;
    /** 生效范围文件名 */
    private List<String> scopeFiles;
    /** 实际召回的来源文件名 */
    private List<String> sources;
    /** 分片级来源引用（编号、文件名、分片序号、原文片段等），用于行内 [n] 引用与点击溯源 */
    private List<SourceReference> references;
    /** 向量召回分片数 */
    private Integer retrievedCount;
    /** 执行的 SQL（结构化查询） */
    private String sql;
    /** SQL 返回行数 */
    private Integer rowCount;
    /** 命中的结构化表展示名 */
    private List<String> tables;
    /** Map-Reduce 覆盖分片数 */
    private Integer chunkCount;
    /** Map-Reduce 批次数 */
    private Integer batchCount;
    /** 是否因超限截断 */
    private Boolean truncated;
    /** Tool Calling 兜底：每次工具调用的轨迹 */
    private List<ToolCallTrace> tools;
    /** 降级说明 */
    private String fallbackNote;
    /** 多轮指代改写后的独立问句（未改写时不返回） */
    private String rewrittenQuery;
}
