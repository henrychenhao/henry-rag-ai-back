-- RAG 效果评估 P3：评估集用例、评估运行记录、线上问答观测日志

CREATE TABLE IF NOT EXISTS `kb_eval_case` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `question` VARCHAR(1000) NOT NULL COMMENT '评估问题',
    `category` VARCHAR(64) NULL COMMENT '分类',
    `expected_files` VARCHAR(1000) NULL COMMENT '期望来源文件 JSON 数组',
    `expected_keywords` VARCHAR(1000) NULL COMMENT '期望答案关键词 JSON 数组',
    `unanswerable` TINYINT NOT NULL DEFAULT 0 COMMENT '1 表示知识库无答案',
    `enabled` TINYINT NOT NULL DEFAULT 1,
    `remark` VARCHAR(500) NULL,
    `create_time` DATETIME NULL,
    `update_time` DATETIME NULL,
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='RAG 评估集用例';

CREATE TABLE IF NOT EXISTS `kb_eval_run` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `status` VARCHAR(16) NOT NULL COMMENT 'RUNNING / DONE / FAILED',
    `total` INT NULL,
    `progress_current` INT NULL,
    `progress_total` INT NULL,
    `source_recall` DOUBLE NULL,
    `context_precision` DOUBLE NULL,
    `faithfulness` DOUBLE NULL,
    `refusal_accuracy` DOUBLE NULL,
    `keyword_hit_rate` DOUBLE NULL,
    `avg_latency_ms` DOUBLE NULL,
    `result_json` LONGTEXT NULL,
    `error_message` VARCHAR(500) NULL,
    `trigger_source` VARCHAR(32) NULL,
    `create_time` DATETIME NULL,
    `finish_time` DATETIME NULL,
    PRIMARY KEY (`id`),
    KEY `idx_eval_run_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='RAG 评估运行记录';

CREATE TABLE IF NOT EXISTS `kb_qa_log` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NULL,
    `session_id` BIGINT NULL,
    `question` VARCHAR(1000) NULL,
    `mode` VARCHAR(32) NULL,
    `answered` TINYINT NOT NULL DEFAULT 0,
    `has_citation` TINYINT NOT NULL DEFAULT 0,
    `refused` TINYINT NOT NULL DEFAULT 0,
    `reference_count` INT NULL DEFAULT 0,
    `grounding_status` VARCHAR(16) NULL,
    `grounding_issue_count` INT NULL DEFAULT 0,
    `latency_ms` INT NULL,
    `feedback` VARCHAR(16) NULL,
    `feedback_note` VARCHAR(500) NULL,
    `feedback_time` DATETIME NULL,
    `create_time` DATETIME NULL,
    PRIMARY KEY (`id`),
    KEY `idx_qa_create_time` (`create_time`),
    KEY `idx_qa_session` (`session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='线上问答观测日志';
