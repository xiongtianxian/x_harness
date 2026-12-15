-- X-Harness v3 迁移：任务中心对话框化 + 多智能体协作
-- 1) 会话可绑定「智能体团队」，每个会话成员可覆盖角色
-- 2) 每个任务记录本轮参与的智能体、协作模式、最终回复正文
-- 3) 每个任务按阶段记录每个智能体的执行过程（模型 / 输出 / 状态）
-- 4) 智能体区分内置 / 自定义
-- 幂等执行：可重复运行
USE x_harness;

-- ============ 智能体内置标记 ============
DROP PROCEDURE IF EXISTS add_col_if_missing;
DELIMITER $$
CREATE PROCEDURE add_col_if_missing(IN tbl VARCHAR(64), IN col VARCHAR(64), IN ddl VARCHAR(500))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = tbl AND COLUMN_NAME = col
  ) THEN
    SET @s = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN ', ddl);
    PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_col_if_missing('agent', 'builtin', 'builtin TINYINT DEFAULT 0 COMMENT ''1内置 0自定义'' AFTER icon');
UPDATE agent SET builtin = 1 WHERE id IN (1, 2, 3);

-- ============ 会话智能体团队 ============
CREATE TABLE IF NOT EXISTS session_agent (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  agent_id BIGINT NOT NULL,
  role VARCHAR(16) NOT NULL DEFAULT 'MEMBER' COMMENT 'LEAD 主控 / MEMBER 协作',
  role_label VARCHAR(32) DEFAULT '协作' COMMENT '展示用角色名，如 执行/审查/规划',
  ord INT DEFAULT 0 COMMENT '协作顺序，0 为主控',
  enabled TINYINT DEFAULT 1,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_session_agent (session_id, agent_id),
  KEY idx_sa_agent (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话智能体团队';

-- 历史会话：把会话原有 agent_id 回填为团队主控
INSERT IGNORE INTO session_agent (session_id, agent_id, role, role_label, ord, enabled)
SELECT s.id, s.agent_id, 'LEAD', '主控', 0, 1
FROM agent_session s
WHERE s.agent_id IS NOT NULL AND s.status = 'ACTIVE';

-- ============ 任务扩展：本轮参战智能体 / 协作模式 / 回复正文 ============
CALL add_col_if_missing('ai_task', 'agent_ids', 'agent_ids VARCHAR(255) COMMENT ''本轮参与的智能体ID，逗号分隔，按协作顺序''');
CALL add_col_if_missing('ai_task', 'collab_mode', 'collab_mode VARCHAR(16) DEFAULT ''SINGLE'' COMMENT ''SINGLE 单智能体 / TEAM 多智能体协作''');
CALL add_col_if_missing('ai_task', 'result_text', 'result_text MEDIUMTEXT COMMENT ''智能体最终回复正文，用于对话流展示''');
CALL add_col_if_missing('ai_task', 'title', 'title VARCHAR(255) COMMENT ''对话标题，取任务描述摘要''');

UPDATE ai_task t
JOIN agent_session s ON s.id = t.session_id
SET t.agent_ids = CAST(s.agent_id AS CHAR)
WHERE (t.agent_ids IS NULL OR t.agent_ids = '') AND s.agent_id IS NOT NULL;

UPDATE ai_task SET collab_mode = 'SINGLE' WHERE collab_mode IS NULL;

-- ============ 任务内智能体执行阶段 ============
CREATE TABLE IF NOT EXISTS task_agent_run (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT NOT NULL,
  agent_id BIGINT,
  agent_name VARCHAR(64),
  agent_icon VARCHAR(16),
  role_label VARCHAR(32),
  model_name VARCHAR(64),
  model_key VARCHAR(128),
  ord INT DEFAULT 0,
  status VARCHAR(16) DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/DONE/FAILED',
  output MEDIUMTEXT,
  error_msg TEXT,
  started_at DATETIME,
  finished_at DATETIME,
  KEY idx_tar_task (task_id, ord)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务内智能体执行阶段';

DROP PROCEDURE IF EXISTS add_col_if_missing;
