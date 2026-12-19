package com.henry.rag.structured;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 结构化表字段元信息（持久化在 structured_data.field_info 中）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StructuredColumn {
    /** 物理列名（如 class_name） */
    private String name;
    /** MySQL 列类型（如 VARCHAR(64) / INT） */
    private String type;
    /** 字段中文说明 */
    private String description;
    /** 示例值，帮助 LLM 理解取值格式（如班级名称的实际写法） */
    private List<String> samples;
}
