package com.henry.rag.access;

import com.henry.rag.utils.DocVersioning;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 访问控制表的幂等初始化：启动时自动建表、补齐 ali_oss_file.uploader_id、
 * 回填历史 doc_key，并创建内置 ADMIN 角色、绑定历史 admin 账号。
 * 与 sql/migration-20261221-access-control.sql 保持一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccessSchemaInitializer {

    private final JdbcTemplate jdbcTemplate;

    @PostConstruct
    public void ensureSchema() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `sys_role` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `code` VARCHAR(64) NOT NULL,
                      `name` VARCHAR(128) NOT NULL,
                      `description` VARCHAR(512) NULL,
                      `built_in` TINYINT(1) NOT NULL DEFAULT 0,
                      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                      PRIMARY KEY (`id`),
                      UNIQUE KEY `uk_sys_role_code` (`code`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色'
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `sys_user_role` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `user_id` BIGINT NOT NULL,
                      `role_id` BIGINT NOT NULL,
                      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      PRIMARY KEY (`id`),
                      UNIQUE KEY `uk_user_role` (`user_id`, `role_id`),
                      KEY `idx_user_role_role` (`role_id`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-角色关联'
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `sys_role_resource` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `role_id` BIGINT NOT NULL,
                      `resource_type` VARCHAR(32) NOT NULL DEFAULT 'DOC',
                      `resource_id` VARCHAR(512) NOT NULL,
                      `permission` VARCHAR(32) NOT NULL DEFAULT 'VIEW',
                      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      PRIMARY KEY (`id`),
                      UNIQUE KEY `uk_role_resource` (`role_id`, `resource_type`, `resource_id`, `permission`),
                      KEY `idx_role_resource_res` (`resource_type`, `resource_id`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色-资源授权'
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `sys_audit_log` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `user_id` BIGINT NULL,
                      `action` VARCHAR(64) NOT NULL,
                      `resource_type` VARCHAR(32) NULL,
                      `resource_id` VARCHAR(512) NULL,
                      `detail` VARCHAR(2000) NULL,
                      `result` VARCHAR(16) NOT NULL DEFAULT 'ALLOW',
                      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      PRIMARY KEY (`id`),
                      KEY `idx_audit_user_time` (`user_id`, `create_time`),
                      KEY `idx_audit_action_time` (`action`, `create_time`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='访问审计日志'
                    """);
            addUploaderColumn();
            backfillDocKey();
            seedAdminRole();
        } catch (Exception e) {
            log.warn("初始化访问控制表失败（权限控制可能不可用）: {}", e.getMessage());
        }
    }

    private void addUploaderColumn() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ali_oss_file' AND COLUMN_NAME = 'uploader_id'",
                Integer.class);
        if (count != null && count > 0) {
            return;
        }
        jdbcTemplate.execute("ALTER TABLE `ali_oss_file` ADD COLUMN `uploader_id` BIGINT NULL COMMENT '上传人用户 ID（所有者，可管理该资料）' AFTER `owner`");
        log.info("ali_oss_file 已补充列 uploader_id");
    }

    private void backfillDocKey() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, file_name FROM ali_oss_file WHERE doc_key IS NULL OR doc_key = ''");
        for (Map<String, Object> row : rows) {
            Object id = row.get("id");
            Object fileName = row.get("file_name");
            String docKey = DocVersioning.docKey(fileName == null ? null : String.valueOf(fileName));
            if (id != null && docKey != null) {
                jdbcTemplate.update("UPDATE ali_oss_file SET doc_key = ? WHERE id = ?", docKey, id);
            }
        }
        if (!rows.isEmpty()) {
            log.info("ali_oss_file 已回填 doc_key {} 条", rows.size());
        }
    }

    private void seedAdminRole() {
        List<Map<String, Object>> roles = jdbcTemplate.queryForList(
                "SELECT id FROM sys_role WHERE code = 'ADMIN' LIMIT 1");
        Long adminRoleId;
        if (roles.isEmpty()) {
            jdbcTemplate.update(
                    "INSERT INTO sys_role (code, name, description, built_in) VALUES ('ADMIN', '超级管理员', '内置角色，拥有全部资料权限与系统管理权限', 1)");
            adminRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'ADMIN' LIMIT 1", Long.class);
            log.info("已创建内置角色 ADMIN（id={}）", adminRoleId);
        } else {
            adminRoleId = ((Number) roles.get(0).get("id")).longValue();
        }
        if (adminRoleId == null) {
            return;
        }
        List<Map<String, Object>> admins = jdbcTemplate.queryForList(
                "SELECT id FROM tb_user WHERE user_name = 'admin'");
        for (Map<String, Object> row : admins) {
            long userId = ((Number) row.get("id")).longValue();
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id = ?",
                    Integer.class, userId, adminRoleId);
            if (exists == null || exists == 0) {
                jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", userId, adminRoleId);
                log.info("已将 admin 账号（id={}）绑定内置角色 ADMIN", userId);
            }
        }
    }
}
