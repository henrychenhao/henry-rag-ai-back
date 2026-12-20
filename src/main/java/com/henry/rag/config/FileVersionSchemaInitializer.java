package com.henry.rag.config;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 资料版本字段的幂等初始化：老库启动时自动补齐 ali_oss_file 的版本/生命周期列与索引，
 * 与 sql/migration-20261220-file-version.sql 保持一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileVersionSchemaInitializer {

    private static final String TABLE = "ali_oss_file";

    private final JdbcTemplate jdbcTemplate;

    @PostConstruct
    public void ensureColumns() {
        try {
            addColumnIfMissing("doc_key",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `doc_key` VARCHAR(512) NULL COMMENT '逻辑文档标识（规范化文件名）' AFTER `file_name`");
            addColumnIfMissing("version",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `version` INT NOT NULL DEFAULT 1 COMMENT '同一 doc_key 下的版本号，从 1 递增' AFTER `doc_key`");
            addColumnIfMissing("doc_status",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `doc_status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE 生效 / SUPERSEDED 被新版替代 / EXPIRED 过期 / ARCHIVED 归档' AFTER `version`");
            addColumnIfMissing("prev_version_id",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `prev_version_id` BIGINT NULL COMMENT '上一版本文件 ID' AFTER `doc_status`");
            addColumnIfMissing("content_hash",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `content_hash` VARCHAR(64) NULL COMMENT '原始文件内容 SHA-256，用于识别内容是否变化' AFTER `prev_version_id`");
            addColumnIfMissing("effective_from",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `effective_from` DATETIME NULL COMMENT '生效时间' AFTER `content_hash`");
            addColumnIfMissing("effective_to",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `effective_to` DATETIME NULL COMMENT '失效时间（为空表示长期有效）' AFTER `effective_from`");
            addColumnIfMissing("review_cycle_days",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `review_cycle_days` INT NULL COMMENT '复核周期（天）' AFTER `effective_to`");
            addColumnIfMissing("owner",
                    "ALTER TABLE `ali_oss_file` ADD COLUMN `owner` VARCHAR(64) NULL COMMENT '资料负责人' AFTER `review_cycle_days`");
            addIndexIfMissing("idx_doc_key_status",
                    "ALTER TABLE `ali_oss_file` ADD KEY `idx_doc_key_status` (`doc_key`, `doc_status`)");
            addIndexIfMissing("idx_status_effective",
                    "ALTER TABLE `ali_oss_file` ADD KEY `idx_status_effective` (`doc_status`, `effective_to`)");
        } catch (Exception e) {
            log.warn("初始化 ali_oss_file 版本字段失败（资料版本替换可能不可用）: {}", e.getMessage());
        }
    }

    private void addColumnIfMissing(String column, String ddl) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                Integer.class, TABLE, column);
        if (count != null && count > 0) {
            return;
        }
        jdbcTemplate.execute(ddl);
        log.info("ali_oss_file 已补充列 {}", column);
    }

    private void addIndexIfMissing(String index, String ddl) {
        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?",
                String.class, TABLE, index);
        if (indexes != null && !indexes.isEmpty()) {
            return;
        }
        jdbcTemplate.execute(ddl);
        log.info("ali_oss_file 已补充索引 {}", index);
    }
}
