package com.henry.rag.structured;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Text-to-SQL 服务：让大模型基于已登记的结构化表生成只读 SQL，
 * 经 {@link SqlGuard} 校验后在 MySQL 上执行；失败时带上错误信息重试一次。
 */
@Slf4j
@Service
public class StructuredQueryService {

    private static final int MAX_ATTEMPTS = 2;
    private static final int MAX_PROMPT_ROWS = 80;

    private final ChatClient sqlClient;
    private final JdbcTemplate jdbcTemplate;

    public StructuredQueryService(ChatModel chatModel, JdbcTemplate jdbcTemplate) {
        this.sqlClient = ChatClient.builder(chatModel).build();
        this.jdbcTemplate = jdbcTemplate;
    }

    private static final String SQL_SYSTEM_PROMPT = """
            你是一名严谨的 MySQL 数据分析师。请根据用户问题与给定的表结构，只输出一条只读 SELECT 语句。
            要求：
            1. 只能查询给定的表，禁止任何写操作；
            2. 不要使用 WITH / CTE、不要使用注释、不要输出多条语句、不要使用 UNION；
            3. 中文字段值注意全角/半角括号（如 一（1）班），不确定写法时可使用 LIKE 模糊匹配；
            4. 只输出 SQL 本身，不要使用 markdown 代码块，不要任何解释；
            5. 统计/计数类问题直接返回统计值或分组结果；明细查询最多返回 200 行，必要时加 LIMIT；
            6. 列名请使用有意义的英文别名（如 total、student_count），方便结果展示。
            """;

    /**
     * 执行自然语言 → SQL → 查询。
     */
    public StructuredQueryResult execute(String question, List<StructuredTableMeta> tables) {
        List<String> tableLabels = tables == null ? List.of()
                : tables.stream().map(StructuredTableMeta::getDisplayName).toList();
        if (tables == null || tables.isEmpty()) {
            return StructuredQueryResult.builder()
                    .success(false).error("没有可用的结构化表").tables(tableLabels).build();
        }
        String schema = buildSchema(tables);
        Set<String> allowed = new LinkedHashSet<>();
        for (StructuredTableMeta t : tables) {
            allowed.add(t.getTableName().toLowerCase(Locale.ROOT));
        }

        String previousSql = null;
        String lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            String rawSql;
            try {
                rawSql = generateSql(question, schema, previousSql, lastError);
            } catch (Exception e) {
                lastError = "生成 SQL 失败：" + e.getMessage();
                log.warn("Text-to-SQL 第 {} 次生成失败: {}", attempt, lastError);
                continue;
            }
            try {
                String sql = SqlGuard.validateAndNormalize(rawSql, allowed);
                List<String> columns = new ArrayList<>();
                List<List<String>> rows = executeQuery(sql, columns);
                return StructuredQueryResult.builder()
                        .success(true)
                        .sql(sql)
                        .columns(columns)
                        .rows(rows)
                        .rowCount(rows.size())
                        .tables(tableLabels)
                        .build();
            } catch (Exception e) {
                previousSql = rawSql;
                lastError = e.getMessage();
                log.warn("Text-to-SQL 第 {} 次失败: {} | SQL: {}", attempt, lastError, rawSql);
            }
        }
        return StructuredQueryResult.builder()
                .success(false)
                .sql(previousSql)
                .error(lastError)
                .tables(tableLabels)
                .build();
    }

    private String generateSql(String question, String schema, String previousSql, String previousError) {
        StringBuilder user = new StringBuilder();
        user.append("【可用表结构】\n").append(schema).append("\n\n");
        user.append("【用户问题】\n").append(question).append("\n");
        if (previousSql != null && previousError != null) {
            user.append("\n【上一次生成的 SQL 无法执行，请修正后重新只输出 SQL】\n")
                    .append("上一次 SQL：").append(previousSql).append("\n")
                    .append("错误信息：").append(previousError).append("\n");
        }
        String content = sqlClient.prompt()
                .system(SQL_SYSTEM_PROMPT)
                .user(user.toString())
                .call()
                .content();
        return content == null ? "" : content.strip();
    }

    private List<List<String>> executeQuery(String sql, List<String> columns) {
        return jdbcTemplate.execute((ConnectionCallback<List<List<String>>>) conn -> {
            try (Statement statement = conn.createStatement()) {
                statement.setMaxRows(SqlGuardLimits.MAX_ROWS);
                statement.setQueryTimeout(8);
                try (ResultSet rs = statement.executeQuery(sql)) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    for (int i = 1; i <= colCount; i++) {
                        columns.add(meta.getColumnLabel(i));
                    }
                    List<List<String>> rows = new ArrayList<>();
                    while (rs.next()) {
                        List<String> row = new ArrayList<>(colCount);
                        for (int i = 1; i <= colCount; i++) {
                            row.add(formatValue(rs.getObject(i)));
                        }
                        rows.add(row);
                    }
                    return rows;
                }
            }
        });
    }

    private static String formatValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal bd) {
            return bd.stripTrailingZeros().toPlainString();
        }
        return String.valueOf(value);
    }

    private String buildSchema(List<StructuredTableMeta> tables) {
        StringBuilder sb = new StringBuilder();
        for (StructuredTableMeta table : tables) {
            sb.append("表名: ").append(table.getTableName()).append("\n");
            sb.append("数据说明: ").append(table.getDisplayName());
            if (table.getDescription() != null && !table.getDescription().isBlank()) {
                sb.append("（").append(table.getDescription()).append("）");
            }
            sb.append("\n");
            if (table.getFileName() != null && !table.getFileName().isBlank()) {
                sb.append("来源文件: ").append(table.getFileName()).append("\n");
            }
            sb.append("总行数: ").append(table.getRowCount() == null ? "未知" : table.getRowCount()).append("\n");
            sb.append("字段:\n");
            for (StructuredColumn col : table.getColumns()) {
                sb.append("  - ").append(col.getName()).append(" ").append(col.getType())
                        .append("：").append(col.getDescription() == null ? "" : col.getDescription());
                if (col.getSamples() != null && !col.getSamples().isEmpty()) {
                    sb.append("；示例值: ").append(String.join("、", col.getSamples()));
                }
                sb.append("\n");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    /**
     * 把查询结果格式化为 Markdown 表格（用于拼入回答生成的提示词）。
     */
    public static String toMarkdownTable(StructuredQueryResult result) {
        if (result == null || !result.isSuccess() || result.getColumns() == null
                || result.getColumns().isEmpty()) {
            return "（无结果）";
        }
        List<String> columns = result.getColumns();
        StringBuilder sb = new StringBuilder();
        sb.append("| ").append(String.join(" | ", columns)).append(" |\n");
        sb.append("| ").append(String.join(" | ", columns.stream().map(c -> "---").toList())).append(" |\n");
        List<List<String>> rows = result.getRows() == null ? List.of() : result.getRows();
        int limit = Math.min(rows.size(), MAX_PROMPT_ROWS);
        for (int i = 0; i < limit; i++) {
            List<String> row = rows.get(i);
            List<String> cells = new ArrayList<>(columns.size());
            for (int c = 0; c < columns.size(); c++) {
                String cell = c < row.size() && row.get(c) != null ? row.get(c) : "";
                cells.add(cell.replace("|", "\\|").replace("\n", " "));
            }
            sb.append("| ").append(String.join(" | ", cells)).append(" |\n");
        }
        if (rows.size() > limit) {
            sb.append("\n（结果共 ").append(rows.size()).append(" 行，此处仅展示前 ").append(limit).append(" 行）\n");
        }
        return sb.toString();
    }

    /** 与 SqlGuard 保持一致的行数上限，单独抽出来避免重复魔法数 */
    private static final class SqlGuardLimits {
        private static final int MAX_ROWS = 500;
    }
}
