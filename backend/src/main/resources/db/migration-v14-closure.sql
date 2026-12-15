-- X-Harness v14 迁移：闭环修复
-- 1) task_agent_run.attempt：区分「第几次尝试」，重试后只展示最新一轮阶段，历史用量不丢
-- 2) 内置 MySQL MCP 地址改为相对路径：由运行期按 harness.public-base-url 补全，避免写死 localhost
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

CALL add_col_if_missing('task_agent_run', 'attempt',
  'attempt INT NOT NULL DEFAULT 1 COMMENT ''第几次尝试（任务重试时递增）'' AFTER ord');

DROP PROCEDURE IF EXISTS add_col_if_missing;

UPDATE mcp_server
SET url = '/api/mcp/{projectId}/sse'
WHERE builtin = 1
  AND name = 'mysql'
  AND url LIKE 'http://localhost%';
