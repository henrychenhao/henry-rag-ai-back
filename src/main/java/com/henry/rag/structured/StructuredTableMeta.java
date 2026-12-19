package com.henry.rag.structured;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 已登记的结构化表（从 structured_data 解析而来），用于路由与 SQL 生成
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StructuredTableMeta {
    private Long id;
    private Long fileId;
    private String fileName;
    private String tableName;
    private String displayName;
    private String description;
    private Integer rowCount;
    private List<StructuredColumn> columns;
}
