package com.henry.rag.chunking;

/**
 * 知识库文档分片策略。
 *
 * <p>参考主流知识库（Dify / RAGFlow / LlamaIndex 等）的通用做法，
 * 把切分方式开放给使用人按文档类型选择：结构化文档优先按标题/段落切，
 * 普通长文用递归分隔符并带重叠上下文，特殊场景再用固定长度或原生 Token 切分。</p>
 */
public enum ChunkingStrategy {

    DEFAULT_TOKEN("默认 Token（原策略）",
            "沿用 Spring AI 原生 TokenTextSplitter，按 Token 上限切分；与升级前行为一致。",
            800, 0, false),
    RECURSIVE("智能递归",
            "按段落 → 换行 → 句子 → 标点 → 字符逐级回退切分，并带重叠上下文；适合大多数中文文档。",
            600, 80, true),
    PARAGRAPH("段落语义",
            "先按空行/换行识别自然段落，再合并相邻段落至目标长度，保持段落完整；适合制度、文章、报告。",
            600, 80, true),
    HEADING("标题结构",
            "按 Markdown 标题或「第X章 / 第X节」等章节标题分段，超长章节再递归切分；适合手册、规范、教材。",
            800, 0, false),
    SENTENCE("句级合并",
            "严格在句号、问号、感叹号、分号等句子边界切分并合并；适合 FAQ、条款、对话记录。",
            500, 60, true),
    FIXED_SIZE("固定长度",
            "按固定字符数硬切并保留重叠内容；适合日志、代码片段、无结构长文本。",
            500, 50, true);

    private final String label;
    private final String description;
    private final int defaultChunkSize;
    private final int defaultChunkOverlap;
    private final boolean supportOverlap;

    ChunkingStrategy(String label, String description, int defaultChunkSize, int defaultChunkOverlap,
                     boolean supportOverlap) {
        this.label = label;
        this.description = description;
        this.defaultChunkSize = defaultChunkSize;
        this.defaultChunkOverlap = defaultChunkOverlap;
        this.supportOverlap = supportOverlap;
    }

    public String getLabel() {
        return label;
    }

    public String getDescription() {
        return description;
    }

    public int getDefaultChunkSize() {
        return defaultChunkSize;
    }

    public int getDefaultChunkOverlap() {
        return defaultChunkOverlap;
    }

    public boolean isSupportOverlap() {
        return supportOverlap;
    }

    public String getSizeUnit() {
        return this == DEFAULT_TOKEN ? "Token" : "字符";
    }
}
