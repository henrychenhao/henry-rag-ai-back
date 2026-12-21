-- 访问控制（RBAC + 文档级 ACL + 审计）
-- 角色与用户多对多；角色资源绑定稳定 doc_key；权限动作为 VIEW / MANAGE

CREATE TABLE IF NOT EXISTS `sys_role` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code` VARCHAR(64) NOT NULL COMMENT '角色编码（ADMIN 为内置超级管理员）',
  `name` VARCHAR(128) NOT NULL COMMENT '角色名称',
  `description` VARCHAR(512) NULL COMMENT '角色说明',
  `built_in` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否内置角色（不可删除）',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sys_role_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE IF NOT EXISTS `sys_user_role` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NOT NULL COMMENT '用户 ID',
  `role_id` BIGINT NOT NULL COMMENT '角色 ID',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_role` (`user_id`, `role_id`),
  KEY `idx_user_role_role` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-角色关联';

CREATE TABLE IF NOT EXISTS `sys_role_resource` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `role_id` BIGINT NOT NULL COMMENT '角色 ID',
  `resource_type` VARCHAR(32) NOT NULL DEFAULT 'DOC' COMMENT '资源类型：DOC 文档',
  `resource_id` VARCHAR(512) NOT NULL COMMENT '资源标识：文档 doc_key',
  `permission` VARCHAR(32) NOT NULL DEFAULT 'VIEW' COMMENT '动作：VIEW 可检索引用/查看，MANAGE 可上传换版删除',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_role_resource` (`role_id`, `resource_type`, `resource_id`, `permission`),
  KEY `idx_role_resource_res` (`resource_type`, `resource_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色-资源授权';

CREATE TABLE IF NOT EXISTS `sys_audit_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NULL COMMENT '操作用户 ID（0 表示系统任务）',
  `action` VARCHAR(64) NOT NULL COMMENT '动作：LOGIN/RAG_QUERY/FILE_UPLOAD/FILE_DELETE/FILE_DOWNLOAD 等',
  `resource_type` VARCHAR(32) NULL COMMENT '资源类型',
  `resource_id` VARCHAR(512) NULL COMMENT '资源标识',
  `detail` VARCHAR(2000) NULL COMMENT '详情（授权范围摘要、拒绝原因等）',
  `result` VARCHAR(16) NOT NULL DEFAULT 'ALLOW' COMMENT '结果：ALLOW / DENY',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_audit_user_time` (`user_id`, `create_time`),
  KEY `idx_audit_action_time` (`action`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='访问审计日志';

-- 资料上传人（所有者）：其为自行上传资料的隐式 MANAGER
ALTER TABLE `ali_oss_file` ADD COLUMN `uploader_id` BIGINT NULL COMMENT '上传人用户 ID（所有者，可管理该资料）' AFTER `owner`;
