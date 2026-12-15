-- X-Harness v5 迁移：token 用量采集
-- 每个智能体阶段记录本阶段真实消耗（来自执行器 --output stream-json 的 usage 事件），
-- 用于「用量统计」页面：用户看自己、管理员看全员。
-- 幂等执行：可重复运行
USE x_harness;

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

CALL add_col_if_missing('task_agent_run', 'input_tokens',  'input_tokens INT NULL COMMENT ''本阶段输入 token'' AFTER model_key');
CALL add_col_if_missing('task_agent_run', 'output_tokens', 'output_tokens INT NULL COMMENT ''本阶段输出 token'' AFTER input_tokens');
CALL add_col_if_missing('task_agent_run', 'cost_usd',      'cost_usd DECIMAL(12,6) NULL COMMENT ''本阶段费用(美元, 执行器返回)'' AFTER output_tokens');
CALL add_col_if_missing('task_agent_run', 'num_turns',     'num_turns INT NULL COMMENT ''本阶段推理轮数'' AFTER cost_usd');
CALL add_col_if_missing('task_agent_run', 'orca_session_id', 'orca_session_id VARCHAR(64) NULL COMMENT ''底层 Agent 会话 ID, 便于溯源'' AFTER num_turns');

DROP PROCEDURE IF EXISTS add_idx_if_missing;
DELIMITER $$
CREATE PROCEDURE add_idx_if_missing(IN tbl VARCHAR(64), IN idx VARCHAR(64), IN ddl VARCHAR(500))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = tbl AND INDEX_NAME = idx
  ) THEN
    SET @s = CONCAT('ALTER TABLE `', tbl, '` ADD ', ddl);
    PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_idx_if_missing('task_agent_run', 'idx_tar_finished', 'KEY idx_tar_finished (finished_at)');
CALL add_idx_if_missing('task_agent_run', 'idx_tar_model',    'KEY idx_tar_model (model_key)');
CALL add_idx_if_missing('task_agent_run', 'idx_tar_agent',    'KEY idx_tar_agent (agent_id)');

DROP PROCEDURE IF EXISTS add_col_if_missing;
DROP PROCEDURE IF EXISTS add_idx_if_missing;

-- 历史数据：旧阶段没有用量，保持 NULL 表示「未采集」，统计时按 0 处理但不参与均值
-- 想区分「真 0」与「未采集」时用 IS NULL 判断。
