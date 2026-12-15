-- X-Harness v8 迁移：人员负责人标记
--
-- person.leader：1 = 项目负责人（可在项目管理里新建、编辑项目），0 = 普通成员。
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

CALL add_col_if_missing('person', 'leader',
  'leader TINYINT DEFAULT 0 COMMENT ''1=项目负责人（可新建/编辑项目），0=普通成员'' AFTER status');

-- 历史数据默认非负责人
UPDATE person SET leader = 0 WHERE leader IS NULL;

DROP PROCEDURE IF EXISTS add_col_if_missing;
