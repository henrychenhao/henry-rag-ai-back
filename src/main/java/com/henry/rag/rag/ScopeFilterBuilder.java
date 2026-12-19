package com.henry.rag.rag;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 动态知识库隔离：把「文档范围」转换成 Milvus 元数据过滤表达式。
 *
 * <p>上传时 Tika 解析出的每个分片都会携带 metadata.source = 原文件名
 * （旧数据同样具备该字段），因此按 source 过滤对历史向量同样生效。</p>
 */
public final class ScopeFilterBuilder {

    private ScopeFilterBuilder() {
    }

    /**
     * 构造 Milvus 过滤表达式，如：source in ['a.pdf', 'b.doc']。
     *
     * @param fileNames 限定文件名列表；为空表示不限定范围（返回 null）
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

    private static String quote(String value) {
        String escaped = value.replace("\\", "\\\\").replace("'", "\\'");
        return "'" + escaped + "'";
    }
}
