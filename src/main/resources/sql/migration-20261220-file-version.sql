-- 资料过期更新 P0：ali_oss_file 增加逻辑文档、版本与生命周期字段
-- 同一 doc_key 视为同一份资料，再次上传同名文件会生成新版本并下线旧版本（旧向量/旧结构化表清理，OSS 保留供历史引用追溯）
ALTER TABLE `ali_oss_file`
    ADD COLUMN `doc_key` VARCHAR(512) NULL COMMENT '逻辑文档标识（规范化文件名）' AFTER `file_name`,
    ADD COLUMN `version` INT NOT NULL DEFAULT 1 COMMENT '同一 doc_key 下的版本号，从 1 递增' AFTER `doc_key`,
    ADD COLUMN `doc_status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE 生效 / SUPERSEDED 被新版替代 / EXPIRED 过期 / ARCHIVED 归档' AFTER `version`,
    ADD COLUMN `prev_version_id` BIGINT NULL COMMENT '上一版本文件 ID' AFTER `doc_status`,
    ADD COLUMN `content_hash` VARCHAR(64) NULL COMMENT '原始文件内容 SHA-256，用于识别内容是否变化' AFTER `prev_version_id`,
    ADD COLUMN `effective_from` DATETIME NULL COMMENT '生效时间' AFTER `content_hash`,
    ADD COLUMN `effective_to` DATETIME NULL COMMENT '失效时间（为空表示长期有效）' AFTER `effective_from`,
    ADD COLUMN `review_cycle_days` INT NULL COMMENT '复核周期（天）' AFTER `effective_to`,
    ADD COLUMN `owner` VARCHAR(64) NULL COMMENT '资料负责人' AFTER `review_cycle_days`,
    ADD KEY `idx_doc_key_status` (`doc_key`, `doc_status`),
    ADD KEY `idx_status_effective` (`doc_status`, `effective_to`);
