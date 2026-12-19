package com.henry.rag.structured;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * CSV / 分隔符文本表格的结构化抽取器。
 *
 * <p>仅当文件为 .csv 或以逗号/制表符/分号分隔的多行文本时触发；
 * 第一行作为表头，列物理名统一为 col_1..col_N，原表头保留在字段说明与示例中，
 * 数值列自动推断为 BIGINT / DECIMAL，其余为 VARCHAR(255)。</p>
 */
public final class CsvTableExtractor {

    private static final Pattern INT_PATTERN = Pattern.compile("^-?\\d{1,18}$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?\\d+(\\.\\d+)?$");
    private static final int MAX_ROWS = 5000;

    private CsvTableExtractor() {
    }

    public static Optional<ExtractedTable> extract(String fileName, String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String[] lines = text.split("\\R");
        List<String> nonBlank = new ArrayList<>();
        for (String line : lines) {
            if (line != null && !line.isBlank()) {
                nonBlank.add(line.strip());
            }
        }
        if (nonBlank.size() < 2) {
            return Optional.empty();
        }

        char delimiter = detectDelimiter(nonBlank);
        if (delimiter == 0) {
            return Optional.empty();
        }

        List<List<String>> parsed = new ArrayList<>();
        for (String line : nonBlank) {
            List<String> cells = parseLine(line, delimiter);
            if (cells.size() >= 2) {
                parsed.add(cells);
            }
        }
        if (parsed.size() < 2) {
            return Optional.empty();
        }

        List<String> header = parsed.get(0);
        int colCount = header.size();
        if (colCount < 2 || colCount > 60) {
            return Optional.empty();
        }

        // 行数据：只保留列数与表头一致的记录，避免正文段落被误当成数据
        List<List<String>> dataRows = new ArrayList<>();
        for (int i = 1; i < parsed.size(); i++) {
            List<String> row = parsed.get(i);
            if (row.size() == colCount) {
                dataRows.add(row);
            } else if (!dataRows.isEmpty()) {
                // 已经进入数据区后出现列数不一致，视为混入的正文，停止解析
                break;
            }
        }
        if (dataRows.isEmpty()) {
            return Optional.empty();
        }
        boolean explicitlyCsv = fileName != null && fileName.toLowerCase().endsWith(".csv");
        if (!explicitlyCsv && dataRows.size() < 2) {
            return Optional.empty();
        }

        List<StructuredColumn> columns = new ArrayList<>(colCount);
        for (int c = 0; c < colCount; c++) {
            String headerName = header.get(c) == null ? "" : header.get(c).strip();
            if (headerName.isEmpty()) {
                headerName = "列" + (c + 1);
            }
            String type = inferType(dataRows, c);
            Set<String> samples = new LinkedHashSet<>();
            for (List<String> row : dataRows) {
                String v = row.get(c);
                if (v != null && !v.isBlank()) {
                    samples.add(v.strip());
                }
                if (samples.size() >= 5) {
                    break;
                }
            }
            columns.add(StructuredColumn.builder()
                    .name("col_" + (c + 1))
                    .type(type)
                    .description("原表头：" + headerName)
                    .samples(new ArrayList<>(samples))
                    .build());
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (List<String> row : dataRows) {
            if (rows.size() >= MAX_ROWS) {
                break;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            for (int c = 0; c < colCount; c++) {
                String value = row.get(c);
                map.put("col_" + (c + 1), value == null || value.isBlank() ? null : value.strip());
            }
            rows.add(map);
        }

        String baseName = RosterExtractor.stripExtension(fileName);
        String description = String.format(
                "CSV 表格，来源文件「%s」，共 %d 行 × %d 列。字段 col_N 对应原表头见各字段说明。",
                fileName, rows.size(), colCount);

        return Optional.of(ExtractedTable.builder()
                .kind("csv")
                .displayName(baseName)
                .description(description)
                .columns(columns)
                .rows(rows)
                .build());
    }

    private static char detectDelimiter(List<String> lines) {
        String sample = lines.get(0);
        int comma = count(sample, ',');
        int tab = count(sample, '\t');
        int semi = count(sample, ';');
        int max = Math.max(comma, Math.max(tab, semi));
        if (max == 0) {
            return 0;
        }
        if (tab >= comma && tab >= semi) {
            return '\t';
        }
        return comma >= semi ? ',' : ';';
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    private static List<String> parseLine(String line, char delimiter) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == delimiter && !inQuotes) {
                cells.add(cur.toString().strip());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        cells.add(cur.toString().strip());
        return cells;
    }

    private static String inferType(List<List<String>> rows, int colIndex) {
        boolean allInt = true;
        boolean allDecimal = true;
        for (List<String> row : rows) {
            String v = row.get(colIndex);
            if (v == null || v.isBlank()) {
                continue;
            }
            String t = v.strip();
            if (!INT_PATTERN.matcher(t).matches()) {
                allInt = false;
            }
            if (!DECIMAL_PATTERN.matcher(t).matches()) {
                allDecimal = false;
            }
            if (!allDecimal) {
                break;
            }
        }
        if (allInt) {
            return "BIGINT";
        }
        if (allDecimal) {
            return "DECIMAL(20,6)";
        }
        return "VARCHAR(255)";
    }
}
