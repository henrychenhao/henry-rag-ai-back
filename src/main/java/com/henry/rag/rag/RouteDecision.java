package com.henry.rag.rag;

import com.henry.rag.structured.StructuredTableMeta;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Set;

/**
 * 查询路由决策结果
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RouteDecision {
    private RagMode mode;

    /** 生效的文档范围（文件名）；为空表示全部知识库 */
    private List<String> scopeFiles;

    /** 范围来源：selected（显式勾选）/ auto（按问题自动定位）/ all（全部） */
    private String scopeSource;

    /**
     * 生效的文档 doc_key 范围（检索/结构化过滤真正使用的范围）：
     * null 表示不限制（管理员未限定范围或系统内部调用）；空集合表示无任何授权文档。
     */
    private Set<String> scopeDocKeys;

    /** 路由原因（展示给使用人） */
    private String reason;

    /** 显式勾选的文档均已不存在 */
    private boolean scopeUnavailable;

    /** 结构化查询候选表（仅 STRUCTURED_SQL 模式有值） */
    private List<StructuredTableMeta> structuredTables;

    /** 降级说明（如 SQL 失败降级到向量检索） */
    private String fallbackNote;

    /** 多轮指代改写后的独立问句（未改写时为 null） */
    private String rewrittenQuery;
}
