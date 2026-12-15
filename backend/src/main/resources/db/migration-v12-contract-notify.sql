-- X-Harness v12 迁移：需求契约 + 通知
-- project_contract：项目的结构化需求契约（版本化，ACTIVE 为当前生效版本，是业务唯一真值）
-- notification：站内通知（记忆审核、任务结果等）
USE x_harness;

CREATE TABLE IF NOT EXISTS project_contract (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  title VARCHAR(128) NOT NULL,
  content TEXT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  prev_contract_id BIGINT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / ARCHIVED',
  created_by BIGINT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_contract_project (project_id),
  KEY idx_contract_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目需求契约（版本化）';

CREATE TABLE IF NOT EXISTS notification (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  type VARCHAR(30) NOT NULL COMMENT 'MEMORY_PENDING/MEMORY_APPROVED/MEMORY_REJECTED/TASK_DONE/TASK_FAILED',
  title VARCHAR(200) NOT NULL,
  content VARCHAR(500) NULL,
  link VARCHAR(200) NULL,
  read_flag TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_notify_user (user_id, read_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内通知';
