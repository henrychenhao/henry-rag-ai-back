package com.henry.rag.structured;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 花名册/学生名单类文档的结构化抽取器。
 *
 * <p>兼容两种文本形态：</p>
 * <ul>
 *   <li>原始解析文本：班级标题独占一行（如「一（1）班」），下面是「姓名 身份证号 性别」数据行；</li>
 *   <li>向量分片文本（已由 ClassSectionTransformer 改写）：每行带「[一（1）班] 姓名 ...」前缀。</li>
 * </ul>
 *
 * <p>抽取时按（班级 + 姓名 + 身份证号）去重，避免分片重叠导致的重复行；
 * 表头行（含「姓名」「身份证」等字样）会被跳过。</p>
 */
public final class RosterExtractor {

    /** 独占一行的班级标题：一（1）班 / 一年级（1）班 / 一年级1班 */
    private static final Pattern CLASS_HEADER = Pattern.compile(
            "^[一二三四五六七八九十\\d]+(?:年级)?(?:[（(][\\d一二三四五六七八九十]+[）)]|[\\d一二三四五六七八九十]+)班$");

    /** 带班级前缀的数据行：[一（1）班] 张三 360... 男 */
    private static final Pattern PREFIXED_LINE = Pattern.compile("^\\[([^\\]]{1,20}?)\\]\\s*(.+)$");

    /** 学生姓名：2~8 个汉字（允许间隔号） */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[\\u4e00-\\u9fa5·•]{2,8}$");

    /** 身份证号（可能已脱敏为 *） */
    private static final Pattern ID_PATTERN = Pattern.compile("^[0-9Xx*]{6,20}$");

    private static final Pattern GENDER_PATTERN = Pattern.compile("^(男|女)$");

    private RosterExtractor() {
    }

    private record StudentRow(String className, String name, String gender, String idNumber, int seq) {
    }

    public static Optional<ExtractedTable> extract(String fileName, String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String[] lines = text.split("\\R");

        String currentClass = null;
        // 去重键：班级|姓名|身份证号
        Set<String> seen = new LinkedHashSet<>();
        List<StudentRow> rows = new ArrayList<>();
        Map<String, Integer> classSeq = new LinkedHashMap<>();
        Set<String> classNames = new LinkedHashSet<>();

        for (String rawLine : lines) {
            String trimmed = rawLine == null ? "" : rawLine.strip();
            if (trimmed.isEmpty()) {
                continue;
            }

            Matcher prefixed = PREFIXED_LINE.matcher(trimmed);
            if (prefixed.matches() && prefixed.group(1).contains("班")) {
                String cls = normalizeClass(prefixed.group(1));
                String rest = prefixed.group(2).strip();
                currentClass = cls;
                StudentRow row = parseStudentRow(cls, rest, classSeq, seen);
                if (row != null) {
                    rows.add(row);
                    classNames.add(cls);
                }
                continue;
            }

            if (CLASS_HEADER.matcher(trimmed).matches()) {
                currentClass = normalizeClass(trimmed);
                classSeq.putIfAbsent(currentClass, 0);
                continue;
            }

            if (currentClass != null) {
                StudentRow row = parseStudentRow(currentClass, trimmed, classSeq, seen);
                if (row != null) {
                    rows.add(row);
                    classNames.add(currentClass);
                }
            }
        }

        if (rows.size() < 3 || classNames.isEmpty()) {
            return Optional.empty();
        }

        List<StructuredColumn> columns = buildColumns(rows, classNames);
        List<Map<String, Object>> dataRows = new ArrayList<>(rows.size());
        for (StudentRow r : rows) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("class_name", r.className());
            map.put("student_name", r.name());
            map.put("gender", r.gender());
            map.put("id_number", r.idNumber());
            map.put("seq", r.seq());
            dataRows.add(map);
        }

        String baseName = stripExtension(fileName);
        String displayName = baseName + " · 学生名单";
        String description = String.format(
                "学生花名册/分班名单，来源文件「%s」，共 %d 个班级、%d 名学生。字段 class_name 为班级名称（如 一（1）班），student_name 为学生姓名，gender 为性别，id_number 为（脱敏）身份证号，seq 为班内序号。",
                fileName, classNames.size(), rows.size());

        return Optional.of(ExtractedTable.builder()
                .kind("roster")
                .displayName(displayName)
                .description(description)
                .columns(columns)
                .rows(dataRows)
                .build());
    }

    private static StudentRow parseStudentRow(String className, String rest,
                                              Map<String, Integer> classSeq, Set<String> seen) {
        if (rest == null || rest.isBlank()) {
            return null;
        }
        // 表头/说明行
        if (rest.contains("姓名") || rest.contains("身份证") || rest.contains("序号")
                || rest.contains("性别") || rest.startsWith("注") || rest.startsWith("说明")) {
            return null;
        }
        String[] tokens = rest.split("\\s+");
        if (tokens.length < 2) {
            return null;
        }
        String name = tokens[0].strip();
        if (!NAME_PATTERN.matcher(name).matches()) {
            return null;
        }
        String gender = null;
        String idNumber = null;
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i].strip();
            if (GENDER_PATTERN.matcher(token).matches()) {
                gender = token;
            } else if (ID_PATTERN.matcher(token).matches() && idNumber == null) {
                idNumber = token;
            }
        }
        if (gender == null && idNumber == null) {
            return null;
        }
        String key = className + "|" + name + "|" + (idNumber == null ? "" : idNumber);
        if (!seen.add(key)) {
            return null;
        }
        int seq = classSeq.merge(className, 1, Integer::sum);
        return new StudentRow(className, name, gender, idNumber, seq);
    }

    private static List<StructuredColumn> buildColumns(List<StudentRow> rows, Set<String> classNames) {
        List<String> classSamples = new ArrayList<>(classNames);
        if (classSamples.size() > 20) {
            classSamples = new ArrayList<>(classSamples.subList(0, 20));
        }
        List<String> nameSamples = rows.stream().limit(5).map(StudentRow::name).toList();
        return List.of(
                StructuredColumn.builder().name("class_name").type("VARCHAR(64)")
                        .description("班级名称，例如 一（1）班").samples(classSamples).build(),
                StructuredColumn.builder().name("student_name").type("VARCHAR(64)")
                        .description("学生姓名").samples(nameSamples).build(),
                StructuredColumn.builder().name("gender").type("VARCHAR(8)")
                        .description("性别：男 / 女").samples(List.of("男", "女")).build(),
                StructuredColumn.builder().name("id_number").type("VARCHAR(32)")
                        .description("身份证号（可能已脱敏）").samples(List.of()).build(),
                StructuredColumn.builder().name("seq").type("INT")
                        .description("班内序号，按名单顺序从 1 开始").samples(List.of("1", "2", "3")).build()
        );
    }

    private static String normalizeClass(String raw) {
        return raw == null ? "" : raw.strip().replace("(", "（").replace(")", "）");
    }

    static String stripExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int idx = fileName.lastIndexOf('.');
        return idx > 0 ? fileName.substring(0, idx) : fileName;
    }
}
