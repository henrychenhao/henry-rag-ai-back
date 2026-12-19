package com.henry.rag.structured;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text-to-SQL 安全护栏：只允许对登记表白名单执行单条只读 SELECT。
 *
 * <p>校验顺序：去代码块围栏 → 去末尾分号 → 拒绝多语句 / 注释 → 必须 SELECT 开头 →
 * JSqlParser 语法校验 → 提取 FROM/JOIN 表名并做白名单校验 → 屏蔽字符串字面量后做危险关键字校验 →
 * 补齐 LIMIT 200 并限制最大 LIMIT。</p>
 */
public final class SqlGuard {

    /** FROM / JOIN 后的表标识符（支持反引号） */
    private static final Pattern TABLE_REF = Pattern.compile(
            "(?i)\\b(?:from|join)\\s+`?([A-Za-z_][A-Za-z0-9_]*)`?");

    private static final Pattern SINGLE_QUOTED = Pattern.compile("'(?:[^'\\\\]|\\\\.|'')*'");

    private static final Pattern LIMIT_PATTERN = Pattern.compile("(?i)\\blimit\\s+(\\d+)");

    private static final Pattern FORBIDDEN = Pattern.compile(
            "(?i)\\b(insert|update|delete|drop|alter|create|truncate|grant|revoke|merge|call|exec|execute|"
                    + "rename|lock|unlock|handler|load_file|outfile|dumpfile|sleep|benchmark|"
                    + "information_schema|performance_schema|mysql|sys|show|describe|explain|analyze|optimize|"
                    + "repair|flush|kill|shutdown|into|union|procedure|function)\\b|@@");

    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 500;
    private static final int MAX_SQL_LENGTH = 4000;

    private SqlGuard() {
    }

    /**
     * 校验并规范化 SQL。
     *
     * @param rawSql       模型生成的原始 SQL
     * @param allowedTables 允许访问的物理表名（小写）
     * @return 可直接执行的 SQL
     * @throws IllegalArgumentException 校验不通过时抛出，message 可直接反馈给模型重试
     */
    public static String validateAndNormalize(String rawSql, Set<String> allowedTables) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new IllegalArgumentException("SQL 为空");
        }
        String sql = stripCodeFence(rawSql).strip();
        if (sql.endsWith(";")) {
            sql = sql.substring(0, sql.length() - 1).strip();
        }
        if (sql.isEmpty()) {
            throw new IllegalArgumentException("SQL 为空");
        }
        if (sql.contains(";")) {
            throw new IllegalArgumentException("不允许一次执行多条语句");
        }
        if (!sql.matches("(?is)^select\\b.*")) {
            throw new IllegalArgumentException("只允许 SELECT 只读查询");
        }
        if (sql.length() > MAX_SQL_LENGTH) {
            throw new IllegalArgumentException("SQL 过长");
        }

        // 屏蔽单引号字符串字面量后再做注释/关键字/表名检查，避免误伤数据值
        String masked = maskStringLiterals(sql);
        if (masked.contains("--") || masked.contains("/*") || masked.contains("#")) {
            throw new IllegalArgumentException("SQL 中不允许包含注释");
        }
        Matcher forbidden = FORBIDDEN.matcher(masked);
        if (forbidden.find()) {
            throw new IllegalArgumentException("SQL 包含不允许的关键字：" + forbidden.group(1));
        }

        // JSqlParser 语法校验，同时确保是单条 SELECT
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof Select)) {
                throw new IllegalArgumentException("只允许 SELECT 只读查询");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("SQL 语法解析失败：" + e.getMessage());
        }

        // 表白名单校验
        Set<String> lowerAllowed = new LinkedHashSet<>();
        if (allowedTables != null) {
            for (String t : allowedTables) {
                if (t != null) {
                    lowerAllowed.add(t.toLowerCase(Locale.ROOT));
                }
            }
        }
        Set<String> usedTables = new LinkedHashSet<>();
        Matcher tableMatcher = TABLE_REF.matcher(masked);
        while (tableMatcher.find()) {
            usedTables.add(tableMatcher.group(1).toLowerCase(Locale.ROOT));
        }
        if (usedTables.isEmpty()) {
            throw new IllegalArgumentException("SQL 未引用任何已登记的结构化表");
        }
        for (String table : usedTables) {
            if (!lowerAllowed.contains(table)) {
                throw new IllegalArgumentException("不允许访问表：" + table);
            }
        }

        // LIMIT 规范：没有则补默认值；已有则限制最大值
        Matcher limitMatcher = LIMIT_PATTERN.matcher(sql);
        if (limitMatcher.find()) {
            long limit = Long.parseLong(limitMatcher.group(1));
            if (limit > MAX_LIMIT) {
                throw new IllegalArgumentException("LIMIT 不得超过 " + MAX_LIMIT);
            }
        } else {
            sql = sql + " LIMIT " + DEFAULT_LIMIT;
        }
        return sql;
    }

    private static String stripCodeFence(String raw) {
        String s = raw.strip();
        if (s.startsWith("```")) {
            int firstLineEnd = s.indexOf('\n');
            if (firstLineEnd > 0) {
                s = s.substring(firstLineEnd + 1);
            }
            if (s.stripTrailing().endsWith("```")) {
                s = s.stripTrailing();
                s = s.substring(0, s.length() - 3);
            }
        }
        return s.strip();
    }

    private static String maskStringLiterals(String sql) {
        return SINGLE_QUOTED.matcher(sql).replaceAll("''");
    }
}
