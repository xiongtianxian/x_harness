-- X-Harness v13 迁移：记忆召回统计 + 记忆运行配置
-- memory.recall_count / last_recalled_at：召回频次，用于清理冷门脏记忆
-- memory_config：单行配置（任务记忆 TTL、召回 topK、自动审核开关）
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

CALL add_col_if_missing('memory', 'recall_count',
  'recall_count INT NOT NULL DEFAULT 0 COMMENT ''被召回次数'' AFTER conflict_note');
CALL add_col_if_missing('memory', 'last_recalled_at',
  'last_recalled_at DATETIME NULL COMMENT ''最近一次召回时间'' AFTER recall_count');

DROP PROCEDURE IF EXISTS add_col_if_missing;

CREATE TABLE IF NOT EXISTS memory_config (
  id INT PRIMARY KEY,
  task_memory_ttl_days INT NOT NULL DEFAULT 30,
  recall_top_k INT NOT NULL DEFAULT 5,
  auto_approve TINYINT NOT NULL DEFAULT 0 COMMENT '1=项目记忆提案自动通过（保留审计）',
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记忆运行配置（单行）';

INSERT IGNORE INTO memory_config(id) VALUES (1);
