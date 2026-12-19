package com.henry.rag.structured;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 从文档文本中抽取出的结构化表（尚未落库）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExtractedTable {
    /** 抽取器类型：roster / csv */
    private String kind;
    /** 展示名 */
    private String displayName;
    /** 表说明 */
    private String description;
    /** 字段定义（name 为物理列名） */
    private List<StructuredColumn> columns;
    /** 行数据，key 为物理列名 */
    private List<Map<String, Object>> rows;
}
