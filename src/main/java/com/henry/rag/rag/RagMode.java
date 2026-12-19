package com.henry.rag.rag;

/**
 * RAG 查询路由模式
 */
public enum RagMode {
    /** 常规向量检索（未限定范围，检索全部知识库） */
    VECTOR("vector", "知识库检索"),
    /** 限定范围检索（显式勾选文档或按问题自动定位到相关文档） */
    SCOPED_VECTOR("scoped_vector", "限定范围检索"),
    /** 结构化查询：Text-to-SQL 精确统计/筛选 */
    STRUCTURED_SQL("structured_sql", "结构化查询"),
    /** Map-Reduce：全量分片分批提炼后汇总 */
    MAP_REDUCE("map_reduce", "分批总结"),
    /** Tool Calling 兜底：规则路由置信度不足时，由大模型自主选择工具（结构化查询 / 知识库检索） */
    TOOL_CALLING("tool_calling", "工具调用兜底");

    private final String code;
    private final String label;

    RagMode(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }
}
