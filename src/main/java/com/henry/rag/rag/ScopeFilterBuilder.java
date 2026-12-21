package com.henry.rag.rag;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 动态知识库隔离：把「文档范围 / 访问授权范围」转换成 Milvus 元数据过滤表达式。
 *
 * <p>向量集合（Spring AI {@code MilvusVectorStore}）的元数据存放在 JSON 字段 {@code metadata} 中，
 * Spring AI 的过滤表达式转换器会把键名改写为 {@code metadata["key"]}，因此这里传
 * {@code docKey in [...]} / {@code source in [...]} 即可；关键词全文集合（{@code chunk_keyword}）
 * 由本项目直接用 Milvus v2 客户端查询，过滤字段是顶层标量列 {@code doc_key} / {@code source}。</p>
 *
 * <p>约定：传入的 docKey 集合为 {@code null} 表示不限制范围（管理员未勾选文档或系统任务）；
 * 传入空集合表示「无任何授权文档」，必须返回一个恒假过滤条件，绝不能退化为不限范围。</p>
 */
public final class ScopeFilterBuilder {

    private ScopeFilterBuilder() {
    }

    /**
     * 按文件名构造向量集合过滤表达式（兼容旧调用）：source in ['a.pdf', 'b.doc']。
     *
     * @param fileNames 限定文件名列表；为空返回 null（不限制范围）
     */
    public static String build(List<String> fileNames) {
        if (fileNames == null || fileNames.isEmpty()) {
            return null;
        }
        String values = fileNames.stream()
                .filter(n -> n != null && !n.isBlank())
                .map(ScopeFilterBuilder::quote)
                .collect(Collectors.joining(", "));
        if (values.isEmpty()) {
            return null;
        }
        return "source in [" + values + "]";
    }

    /**
     * 按逻辑文档标识构造向量集合过滤表达式：docKey in [...]。
     * 传入 null 返回 null（不限制）；传入空集合返回恒假表达式。
     */
    public static String buildByDocKeys(Set<String> docKeys) {
        if (docKeys == null) {
            return null;
        }
        if (docKeys.isEmpty()) {
            return "docKey in ['__no_access__']";
        }
        String values = docKeys.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(ScopeFilterBuilder::quote)
                .collect(Collectors.joining(", "));
        if (values.isEmpty()) {
            return "docKey in ['__no_access__']";
        }
        return "docKey in [" + values + "]";
    }

    /**
     * 按逻辑文档标识构造关键词全文集合（{@code chunk_keyword}）过滤表达式：doc_key in [...]。
     * 该集合由 Milvus v2 客户端直接查询，过滤字段为顶层列 doc_key（不再经过 Spring AI 转换器）。
     */
    public static String buildKeywordByDocKeys(Set<String> docKeys) {
        if (docKeys == null) {
            return null;
        }
        if (docKeys.isEmpty()) {
            return "doc_key in ['__no_access__']";
        }
        String values = docKeys.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(ScopeFilterBuilder::quote)
                .collect(Collectors.joining(", "));
        if (values.isEmpty()) {
            return "doc_key in ['__no_access__']";
        }
        return "doc_key in [" + values + "]";
    }

    private static String quote(String value) {
        String escaped = value.replace("\\", "\\\\").replace("'", "\\'");
        return "'" + escaped + "'";
    }
}
