-- X-Harness v6 迁移：智能体归属 + 个人级密钥
--
-- 1) agent.owner_id：NULL = 平台内置共享（全员可见、不可改删）；
--                    非 NULL = 用户私有（仅本人可见、本人可改删）。
-- 2) 模型 API Key 的作用域从「平台」下沉到「人 × 模型」，
--    密钥库引用约定改为 person-{personId}-model-{modelId}，DB 不再需要新列。
--    model.api_key_ref 保留但不再参与执行解析（历史数据可留作参考）。
-- 3) GitLab token 按人存放，引用约定 person-{personId}-gitlab。
--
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

CALL add_col_if_missing('agent', 'owner_id',
  'owner_id BIGINT NULL COMMENT ''归属人；NULL=平台内置共享，非 NULL=仅本人可见'' AFTER builtin');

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

CALL add_idx_if_missing('agent', 'idx_agent_owner', 'KEY idx_agent_owner (owner_id)');

-- 内置智能体一律视为平台共享
UPDATE agent SET owner_id = NULL WHERE builtin = 1;

DROP PROCEDURE IF EXISTS add_col_if_missing;
DROP PROCEDURE IF EXISTS add_idx_if_missing;
