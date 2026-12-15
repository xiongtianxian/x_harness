-- X-Harness v10 迁移：记忆管理模块（纯 MySQL 版）
--
-- memory       记忆主表（TASK / PROJECT / PERSONAL）
-- memory_audit 记忆审计日志
-- task_memory  任务临时记忆（用 MySQL 表替代 MongoDB，按 expire_at 定时清理）
-- 幂等执行：可重复运行
USE x_harness;

CREATE TABLE IF NOT EXISTS memory (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  tenant_id BIGINT NOT NULL DEFAULT 1 COMMENT '租户，当前单租户固定 1',
  project_id BIGINT NULL COMMENT '项目记忆必填',
  user_id BIGINT NOT NULL COMMENT '归属人/提交人',
  memory_type VARCHAR(20) NOT NULL COMMENT 'TASK / PROJECT / PERSONAL',
  title VARCHAR(255) NOT NULL,
  content TEXT NOT NULL,
  tags VARCHAR(500) NULL COMMENT '逗号分隔：架构,数据库,权限',
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED/ARCHIVED/INVALID',
  source_type VARCHAR(30) NULL COMMENT 'AGENT / MANUAL',
  source_task_id BIGINT NULL,
  version INT NOT NULL DEFAULT 1,
  prev_memory_id BIGINT NULL COMMENT '上一版本 id',
  reject_reason TEXT NULL,
  conflict_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1=与 docs 契约可能冲突',
  conflict_note VARCHAR(500) NULL,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_memory_project (project_id),
  KEY idx_memory_user (user_id),
  KEY idx_memory_status (status),
  KEY idx_memory_type (memory_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记忆主表';

CREATE TABLE IF NOT EXISTS memory_audit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  memory_id BIGINT NOT NULL,
  operator_user_id BIGINT NOT NULL,
  action VARCHAR(30) NOT NULL COMMENT 'CREATE/REVIEW_PASS/REVIEW_REJECT/EDIT/INVALID/ARCHIVE',
  remark TEXT NULL,
  snapshot TEXT NOT NULL COMMENT '变更时的记忆快照 JSON',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_audit_memory (memory_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记忆审计日志';

CREATE TABLE IF NOT EXISTS task_memory (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  project_id BIGINT NULL,
  content TEXT NOT NULL COMMENT '会话片段、工具轨迹、中间草稿',
  expire_at DATETIME NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_tm_task (task_id),
  KEY idx_tm_expire (expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务临时记忆（MySQL 版）';
