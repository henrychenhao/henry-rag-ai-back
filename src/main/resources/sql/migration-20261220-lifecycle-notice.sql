-- 资料过期更新 P1：资料生命周期提醒表（临期 / 已过期）
CREATE TABLE IF NOT EXISTS `kb_lifecycle_notice` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `file_id` BIGINT NOT NULL COMMENT '对应 ali_oss_file.id',
    `file_name` VARCHAR(255) NULL COMMENT '文件名',
    `doc_key` VARCHAR(512) NULL COMMENT '逻辑文档标识',
    `version` INT NULL COMMENT '版本号',
    `notice_type` VARCHAR(16) NOT NULL COMMENT 'EXPIRING 临期 / EXPIRED 已过期',
    `due_date` DATETIME NULL COMMENT '到期时间',
    `owner` VARCHAR(64) NULL COMMENT '资料负责人',
    `message` VARCHAR(500) NULL COMMENT '提醒文案',
    `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 待处理 / DONE 已处理 / CLOSED 已关闭',
    `handle_action` VARCHAR(32) NULL COMMENT 'RENEW 续期 / OFFLINE 下线 / SUPERSEDED 被新版替代',
    `create_time` DATETIME NULL,
    `update_time` DATETIME NULL,
    PRIMARY KEY (`id`),
    KEY `idx_file_status` (`file_id`, `status`),
    KEY `idx_status_due` (`status`, `due_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资料生命周期提醒';
