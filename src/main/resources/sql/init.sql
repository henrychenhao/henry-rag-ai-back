-- MySQL 5.7 版本适配

-- ----------------------------
-- Table structure for vector_store
-- ----------------------------
DROP TABLE IF EXISTS `vector_store`;
CREATE TABLE `vector_store` (
                                `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
                                `content` TEXT,
                                `metadata` JSON,
                                `embedding` JSON COMMENT '向量数据，存储为JSON数组，原PostgreSQL为vector(1536)',
                                PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ----------------------------
-- Table structure for tb_user
-- ----------------------------
DROP TABLE IF EXISTS `tb_user`;
CREATE TABLE `tb_user` (
                           `id` INT NOT NULL AUTO_INCREMENT,
                           `name` VARCHAR(255) NOT NULL COMMENT '姓名',
                           `user_name` VARCHAR(255) NOT NULL COMMENT '用户名',
                           `password` VARCHAR(255) NOT NULL COMMENT '密码',
                           `phone` VARCHAR(255) NOT NULL COMMENT '手机号',
                           `sex` VARCHAR(255) NOT NULL COMMENT '性别',
                           `id_number` VARCHAR(255) NOT NULL COMMENT '身份证号',
                           `status` INT NOT NULL DEFAULT 1 COMMENT '状态 0：禁用 1：启用',
                           `create_time` DATE COMMENT '创建时间',
                           `update_time` DATE COMMENT '更新时间',
                           `create_user` BIGINT COMMENT '创建人',
                           `update_user` BIGINT COMMENT '修改人',
                           PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=666498 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户表';

-- ----------------------------
-- Records of tb_user
-- ----------------------------
INSERT INTO `tb_user` (`id`, `name`, `user_name`, `password`, `phone`, `sex`, `id_number`, `status`, `create_time`, `update_time`, `create_user`, `update_user`)
VALUES (666497, '管理员', 'admin', '21232f297a57a5a743894a0e4a801fc3', '13800138000', '男', '11010519491231002X', 1, '2025-03-03', '2025-03-03', NULL, NULL);


-- ----------------------------
-- Table structure for ali_oss_file
-- ----------------------------
DROP TABLE IF EXISTS `ali_oss_file`;
CREATE TABLE `ali_oss_file` (
                                `id` BIGINT NOT NULL AUTO_INCREMENT,
                                `file_name` VARCHAR(255) COMMENT '文件名',
                                `doc_key` VARCHAR(512) NULL COMMENT '逻辑文档标识（规范化文件名）',
                                `version` INT NOT NULL DEFAULT 1 COMMENT '同一 doc_key 下的版本号，从 1 递增',
                                `doc_status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE 生效 / SUPERSEDED 被新版替代 / EXPIRED 过期 / ARCHIVED 归档',
                                `prev_version_id` BIGINT NULL COMMENT '上一版本文件 ID',
                                `content_hash` VARCHAR(64) NULL COMMENT '原始文件内容 SHA-256',
                                `effective_from` DATETIME NULL COMMENT '生效时间',
                                `effective_to` DATETIME NULL COMMENT '失效时间（为空表示长期有效）',
                                `review_cycle_days` INT NULL COMMENT '复核周期（天）',
                                `owner` VARCHAR(64) NULL COMMENT '资料负责人',
                                `url` VARCHAR(500) COMMENT '链接地址',
                                `vector_id` TEXT COMMENT '该文件分割出的多段向量文本ID',
                                `chunk_strategy` VARCHAR(32) NULL COMMENT '分片策略（枚举名）',
                                `chunk_count` INT NULL COMMENT '分片数量',
                                `create_time` TIMESTAMP NULL DEFAULT NULL COMMENT '创建时间',
                                `update_time` TIMESTAMP NULL DEFAULT NULL COMMENT '更新时间',
                                PRIMARY KEY (`id`),
                                KEY `idx_doc_key_status` (`doc_key`, `doc_status`),
                                KEY `idx_status_effective` (`doc_status`, `effective_to`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='阿里云OSS文件表';


-- ----------------------------
-- Table structure for log_info
-- ----------------------------
DROP TABLE IF EXISTS `log_info`;
CREATE TABLE `log_info` (
                            `id` BIGINT NOT NULL AUTO_INCREMENT,
                            `method_name` VARCHAR(255) COMMENT '方法名',
                            `class_name` VARCHAR(255) COMMENT '类目',
                            `request_time` DATE COMMENT '请求时间戳',
                            `request_params` TEXT COMMENT '请求参数',
                            `response` TEXT COMMENT '响应结果',
                            PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='日志信息表';


-- ----------------------------
-- Table structure for sensitive_word
-- ----------------------------
DROP TABLE IF EXISTS `sensitive_word`;
CREATE TABLE `sensitive_word` (
                                  `id` INT NOT NULL AUTO_INCREMENT,
                                  `word` VARCHAR(255) COMMENT '敏感词内容',
                                  `category` VARCHAR(255) COMMENT '敏感词类别',
                                  `status` VARCHAR(50) COMMENT '敏感词状态',
                                  `created_at` VARCHAR(50) COMMENT '创建时间戳',
                                  `updated_at` VARCHAR(50) COMMENT '更新时间戳',
                                  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='敏感词表';


-- ----------------------------
-- Table structure for word_frequency
-- ----------------------------
DROP TABLE IF EXISTS `word_frequency`;
CREATE TABLE `word_frequency` (
                                  `id` INT NOT NULL AUTO_INCREMENT,
                                  `word` VARCHAR(255) COMMENT '分词',
                                  `count_num` INT COMMENT '出现频次',
                                  `business_type` VARCHAR(255) COMMENT '业务类型',
                                  `create_time` DATE COMMENT '创建时间',
                                  `update_time` DATE COMMENT '更新时间',
                                  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='词频统计表';


-- ----------------------------
-- Table structure for sensitive_category
-- ----------------------------
DROP TABLE IF EXISTS `sensitive_category`;
CREATE TABLE `sensitive_category` (
                                      `id` INT NOT NULL AUTO_INCREMENT,
                                      `category_name` VARCHAR(255) COMMENT '分类名',
                                      `created_time` DATE COMMENT '创建时间',
                                      `update_time` DATE COMMENT '更新时间',
                                      `status` VARCHAR(50) COMMENT '状态',
                                      PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='敏感词分类表';

-- ----------------------------
-- Table structure for structured_data
-- ----------------------------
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='结构化数据注册表';


-- ----------------------------
-- Table structure for kb_lifecycle_notice
-- ----------------------------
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

-- ----------------------------
-- RAG 效果评估与线上观测（与 migration-20261221-eval-observability.sql 一致）
-- ----------------------------
CREATE TABLE IF NOT EXISTS `kb_eval_case` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `question` VARCHAR(1000) NOT NULL COMMENT '评估问题',
    `category` VARCHAR(64) NULL COMMENT '分类',
    `expected_files` VARCHAR(1000) NULL COMMENT '期望来源文件 JSON 数组',
    `expected_keywords` VARCHAR(1000) NULL COMMENT '期望答案关键词 JSON 数组',
    `unanswerable` TINYINT NOT NULL DEFAULT 0 COMMENT '1 表示知识库无答案',
    `enabled` TINYINT NOT NULL DEFAULT 1,
    `history` VARCHAR(1000) NULL COMMENT '多轮用例的前置对话问题 JSON 数组',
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
    `citation_coverage` DOUBLE NULL,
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
