package com.henry.rag.structured;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.StructuredData;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.StructuredDataMapper;
import com.henry.rag.rag.ScopeFilterBuilder;
import com.henry.rag.utils.DocLifecyclePolicy;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构化数据服务：负责从文档中抽取结构化表、登记到 structured_data，
 * 并提供 Text-to-SQL 所需表元信息与历史文档重建能力。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StructuredDataService {

    private static final Pattern VARCHAR_LENGTH = Pattern.compile("^VARCHAR\\((\\d+)\\)", Pattern.CASE_INSENSITIVE);

    private final StructuredDataMapper structuredDataMapper;
    private final AliOssFileMapper aliOssFileMapper;
    private final JdbcTemplate jdbcTemplate;
    private final VectorStore vectorStore;

    /**
     * 启动时确保注册表存在（幂等）。
     */
    @PostConstruct
    public void ensureRegistryTable() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `structured_data` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
                      `file_id` BIGINT NOT NULL COMMENT '来源文件ID',
                      `table_name` VARCHAR(64) NOT NULL COMMENT '结构化表名',
                      `display_name` VARCHAR(255) NULL COMMENT '展示名称',
                      `description` VARCHAR(1000) NULL COMMENT '表说明',
                      `field_info` TEXT NULL COMMENT '字段信息JSON',
                      `row_count` INT NULL COMMENT '数据行数',
                      `table_created` TINYINT(1) DEFAULT 1 COMMENT '物理表是否已创建',
                      `create_time` DATETIME NULL,
                      `update_time` DATETIME NULL,
                      PRIMARY KEY (`id`),
                      UNIQUE KEY `uk_table_name` (`table_name`),
                      KEY `idx_file_id` (`file_id`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='结构化数据注册表'
                    """);
        } catch (Exception e) {
            log.warn("初始化 structured_data 表失败（不影响向量检索，Text-to-SQL 暂不可用）: {}", e.getMessage());
        }
    }

    /**
     * 查询已登记的结构化表；scopeFileNames 为空表示全部文件。
     */
    public List<StructuredTableMeta> listTables(List<String> scopeFileNames) {
        List<StructuredData> records;
        try {
            records = structuredDataMapper.selectList(
                    new LambdaQueryWrapper<StructuredData>().eq(StructuredData::getTableCreated, true));
        } catch (Exception e) {
            log.debug("读取 structured_data 失败: {}", e.getMessage());
            return List.of();
        }
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        Set<Long> fileIds = new HashSet<>();
        for (StructuredData r : records) {
            if (r.getFileId() != null) {
                fileIds.add(r.getFileId());
            }
        }
        Map<Long, AliOssFile> fileMap = new LinkedHashMap<>();
        if (!fileIds.isEmpty()) {
            try {
                List<AliOssFile> files = aliOssFileMapper.selectBatchIds(fileIds);
                if (files != null) {
                    for (AliOssFile f : files) {
                        fileMap.put(Long.valueOf(f.getId()), f);
                    }
                }
            } catch (Exception e) {
                log.warn("查询结构化表来源文件失败: {}", e.getMessage());
            }
        }

        Set<String> scope = scopeFileNames == null || scopeFileNames.isEmpty()
                ? null : new HashSet<>(scopeFileNames);

        List<StructuredTableMeta> result = new ArrayList<>();
        for (StructuredData r : records) {
            AliOssFile file = r.getFileId() == null ? null : fileMap.get(r.getFileId());
            // 只暴露生效资料的登记表：已下线/已过期/被替代版本的旧表即使暂未清理也不参与 Text-to-SQL
            if (file != null && !DocLifecyclePolicy.isActive(file)) {
                continue;
            }
            String fileName = file == null ? "" : file.getFileName();
            if (scope != null && !scope.contains(fileName)) {
                continue;
            }
            List<StructuredColumn> columns;
            try {
                columns = r.getFieldInfo() == null || r.getFieldInfo().isBlank()
                        ? List.of()
                        : JSON.parseArray(r.getFieldInfo(), StructuredColumn.class);
            } catch (Exception e) {
                columns = List.of();
            }
            result.add(StructuredTableMeta.builder()
                    .id(r.getId())
                    .fileId(r.getFileId())
                    .fileName(fileName)
                    .tableName(r.getTableName())
                    .displayName(r.getDisplayName() == null ? r.getTableName() : r.getDisplayName())
                    .description(r.getDescription())
                    .rowCount(r.getRowCount())
                    .columns(columns)
                    .build());
        }
        result.sort(Comparator.comparing(StructuredTableMeta::getId, Comparator.nullsLast(Long::compareTo)));
        return result;
    }

    /**
     * 从文档文本中抽取结构化表并落库（覆盖该文件已有的结构化表）。
     *
     * @return 是否抽取出结构化表
     */
    public boolean extractAndStore(Long fileId, String fileName, String text) {
        if (fileId == null || text == null || text.isBlank()) {
            return false;
        }
        Optional<ExtractedTable> extracted = RosterExtractor.extract(fileName, text);
        if (extracted.isEmpty() && isDelimitedFile(fileName)) {
            extracted = CsvTableExtractor.extract(fileName, text);
        }
        if (extracted.isEmpty()) {
            return false;
        }
        ExtractedTable table = extracted.get();
        String tableName = tableNameFor(fileId);
        try {
            dropTableQuietly(tableName);
            List<String> columnDefs = new ArrayList<>();
            for (StructuredColumn col : table.getColumns()) {
                columnDefs.add("`" + col.getName() + "` " + col.getType());
            }
            String createSql = "CREATE TABLE `" + tableName + "` ("
                    + "`id` BIGINT NOT NULL AUTO_INCREMENT, "
                    + String.join(", ", columnDefs)
                    + ", PRIMARY KEY (`id`)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
            jdbcTemplate.execute(createSql);

            if (!table.getRows().isEmpty()) {
                List<String> names = table.getColumns().stream().map(StructuredColumn::getName).toList();
                String placeholders = String.join(", ", names.stream().map(n -> "?").toList());
                String colList = String.join(", ", names.stream().map(n -> "`" + n + "`").toList());
                String insertSql = "INSERT INTO `" + tableName + "` (" + colList + ") VALUES (" + placeholders + ")";
                jdbcTemplate.batchUpdate(insertSql, table.getRows(), 200, (ps, row) -> {
                    for (int i = 0; i < names.size(); i++) {
                        StructuredColumn col = table.getColumns().get(i);
                        ps.setObject(i + 1, prepareValue(col, row.get(names.get(i))));
                    }
                });
            }

            structuredDataMapper.delete(new LambdaQueryWrapper<StructuredData>()
                    .eq(StructuredData::getFileId, fileId));
            Date now = new Date();
            structuredDataMapper.insert(StructuredData.builder()
                    .fileId(fileId)
                    .tableName(tableName)
                    .displayName(table.getDisplayName())
                    .description(table.getDescription())
                    .fieldInfo(JSON.toJSONString(table.getColumns()))
                    .rowCount(table.getRows().size())
                    .tableCreated(true)
                    .createTime(now)
                    .updateTime(now)
                    .build());
            log.info("文档「{}」已抽取结构化表 {}（{} 行，{} 列）", fileName, tableName,
                    table.getRows().size(), table.getColumns().size());
            return true;
        } catch (Exception e) {
            log.warn("抽取结构化表失败（fileId={}, file={}）: {}", fileId, fileName, e.getMessage());
            dropTableQuietly(tableName);
            return false;
        }
    }

    /**
     * 删除文件对应的结构化表与登记记录。
     */
    public void deleteByFileId(Long fileId) {
        if (fileId == null) {
            return;
        }
        try {
            List<StructuredData> records = structuredDataMapper.selectList(
                    new LambdaQueryWrapper<StructuredData>().eq(StructuredData::getFileId, fileId));
            if (records != null) {
                for (StructuredData r : records) {
                    dropTableQuietly(r.getTableName());
                }
            }
            structuredDataMapper.delete(new LambdaQueryWrapper<StructuredData>()
                    .eq(StructuredData::getFileId, fileId));
        } catch (Exception e) {
            log.warn("删除文件 {} 的结构化表失败: {}", fileId, e.getMessage());
        }
    }

    /**
     * 为已上传的历史文档重建结构化表（从向量分片还原文本后抽取），
     * 已存在的结构化表会被重建覆盖。
     */
    public Map<String, Object> rebuildAll() {
        List<AliOssFile> files = aliOssFileMapper.selectList(null);
        List<String> rebuilt = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        if (files == null) {
            files = List.of();
        }
        for (AliOssFile file : files) {
            String fileName = file.getFileName();
            try {
                List<Document> chunks = fetchChunks(fileName);
                if (chunks.isEmpty()) {
                    skipped.add(fileName);
                    continue;
                }
                String text = chunks.stream()
                        .sorted(Comparator.comparingInt(StructuredDataService::chunkIndex))
                        .map(Document::getText)
                        .filter(t -> t != null && !t.isBlank())
                        .reduce(new StringBuilder(), (sb, t) -> sb.append(t).append('\n'), StringBuilder::append)
                        .toString();
                boolean ok = extractAndStore(Long.valueOf(file.getId()), fileName, text);
                if (ok) {
                    rebuilt.add(fileName);
                } else {
                    skipped.add(fileName);
                }
            } catch (Exception e) {
                log.warn("重建结构化表失败: {}", fileName, e);
                failed.add(fileName);
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("rebuilt", rebuilt);
        summary.put("skipped", skipped);
        summary.put("failed", failed);
        return summary;
    }

    private List<Document> fetchChunks(String fileName) {
        SearchRequest request = SearchRequest.builder()
                .query(fileName)
                .topK(500)
                .similarityThresholdAll()
                .filterExpression(ScopeFilterBuilder.build(List.of(fileName)))
                .build();
        List<Document> docs = vectorStore.similaritySearch(request);
        return docs == null ? List.of() : docs;
    }

    private static int chunkIndex(Document doc) {
        Object idx = doc.getMetadata() == null ? null : doc.getMetadata().get("chunkIndex");
        if (idx instanceof Number n) {
            return n.intValue();
        }
        return 0;
    }

    /**
     * 物理表名：kb_data_{正数ID} 或 kb_data_n{绝对值ID}。
     * 历史种子数据的文件 ID 为负数，直接拼进表名会引入减号，导致 SQL 解析与校验复杂化，故统一转成字母前缀。
     */
    static String tableNameFor(Long fileId) {
        long id = fileId == null ? 0 : fileId;
        return id < 0 ? "kb_data_n" + Math.abs(id) : "kb_data_" + id;
    }

    private static boolean isDelimitedFile(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase();
        return lower.endsWith(".csv") || lower.endsWith(".tsv");
    }

    private Object prepareValue(StructuredColumn col, Object value) {
        if (value == null) {
            return null;
        }
        String type = col.getType() == null ? "" : col.getType().toUpperCase();
        try {
            if (type.startsWith("BIGINT") || type.startsWith("INT")) {
                if (value instanceof Number n) {
                    return n.longValue();
                }
                String s = value.toString().strip();
                return s.isEmpty() ? null : Long.parseLong(s);
            }
            if (type.startsWith("DECIMAL") || type.startsWith("DOUBLE")) {
                if (value instanceof Number n) {
                    return new BigDecimal(n.toString());
                }
                String s = value.toString().strip();
                return s.isEmpty() ? null : new BigDecimal(s);
            }
        } catch (Exception ignore) {
            // 类型转换失败时退回字符串
        }
        String s = value.toString();
        Matcher m = VARCHAR_LENGTH.matcher(type);
        if (m.find()) {
            int max = Integer.parseInt(m.group(1));
            if (s.length() > max) {
                return s.substring(0, max);
            }
        }
        return s;
    }

    private void dropTableQuietly(String tableName) {
        if (tableName == null || !tableName.matches("[A-Za-z0-9_]+")) {
            return;
        }
        try {
            jdbcTemplate.execute("DROP TABLE IF EXISTS `" + tableName + "`");
        } catch (Exception e) {
            log.debug("DROP TABLE {} 失败: {}", tableName, e.getMessage());
        }
    }
}
