package com.henry.rag.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 回答的来源引用（随 SSE meta 的 references 下发，用于分片级溯源）。
 *
 * <p>每个引用带编号 {@code index}，与回答正文中的 {@code [n]} 标注一一对应；
 * 前端可展示原文件名、分片序号、原文片段，并支持点击展开完整片段。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SourceReference {

    /** 引用类型：向量检索命中的文档分片 */
    public static final String TYPE_CHUNK = "chunk";
    /** 引用类型：结构化查询命中的表/来源文件 */
    public static final String TYPE_STRUCTURED = "structured";

    /** 片段预览的最大长度 */
    private static final int SNIPPET_MAX_CHARS = 160;
    /** 完整原文的最大长度 */
    private static final int CONTENT_MAX_CHARS = 1800;

    /** 引用编号（从 1 开始，对应正文中的 [n]） */
    private Integer index;
    /** 引用类型：chunk / structured */
    private String type;
    /** 来源文件名 */
    private String fileName;
    /** 知识库文件 ID（ali_oss_file.id，可能为空） */
    private String fileId;
    /** 分片序号（从 0 开始，来自向量 metadata.chunkIndex） */
    private Integer chunkIndex;
    /** 原文片段（预览，空白折叠） */
    private String snippet;
    /** 完整原文（截断至上限） */
    private String content;
    /** 向量相似度分数（结构化引用为空） */
    private Double score;
    /** 结构化查询命中的表展示名 */
    private String table;
    /** 结构化查询命中行数 */
    private Integer rowCount;

    /**
     * 由向量检索命中的文档分片构造引用。
     *
     * @param index      引用编号（从 1 开始）
     * @param fileName   来源文件名
     * @param fileId     知识库文件 ID，可为空
     * @param chunkIndex 分片序号，可为空
     * @param text       分片原文
     * @param score      相似度分数，可为空
     */
    public static SourceReference fromChunk(int index, String fileName, String fileId,
                                            Integer chunkIndex, String text, Double score) {
        String plain = text == null ? "" : text.strip();
        return SourceReference.builder()
                .index(index)
                .type(TYPE_CHUNK)
                .fileName(fileName)
                .fileId(blankToNull(fileId))
                .chunkIndex(chunkIndex)
                .snippet(truncate(collapseWhitespace(plain), SNIPPET_MAX_CHARS))
                .content(truncate(plain, CONTENT_MAX_CHARS))
                .score(score)
                .build();
    }

    /**
     * 由结构化查询命中的表构造引用。
     *
     * @param index    引用编号（从 1 开始）
     * @param fileName 来源文件名
     * @param fileId   知识库文件 ID，可为空
     * @param table    表展示名
     * @param rowCount 命中行数
     */
    public static SourceReference fromStructured(int index, String fileName, String fileId,
                                                 String table, Integer rowCount) {
        String tableLabel = table == null || table.isBlank() ? "结构化表" : table.strip();
        String snippet = "结构化表「" + tableLabel + "」"
                + (rowCount == null ? "" : "，本次查询命中 " + rowCount + " 行");
        return SourceReference.builder()
                .index(index)
                .type(TYPE_STRUCTURED)
                .fileName(fileName)
                .fileId(blankToNull(fileId))
                .table(tableLabel)
                .rowCount(rowCount)
                .snippet(snippet)
                .content(snippet)
                .build();
    }

    private static String collapseWhitespace(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").strip();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
