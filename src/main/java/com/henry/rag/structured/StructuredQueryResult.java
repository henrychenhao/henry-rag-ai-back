package com.henry.rag.structured;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Text-to-SQL 执行结果
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StructuredQueryResult {
    private boolean success;
    private String sql;
    private List<String> columns;
    private List<List<String>> rows;
    private int rowCount;
    private String error;
    /** 命中的结构化表展示名 */
    private List<String> tables;
}
