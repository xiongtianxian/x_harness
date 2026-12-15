-- X-Harness v11 迁移：记忆轻量化（记忆只存结论 + 文档指针，不复制文档）
-- memory.ref_doc：记忆指向的 docs 文档路径，召回时提示 Agent 去读文档而不是把文档塞进记忆。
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

CALL add_col_if_missing('memory', 'ref_doc',
  'ref_doc VARCHAR(255) NULL COMMENT ''关联文档路径（如 docs/auth.md），记忆只存结论，正文在 Git'' AFTER content');

DROP PROCEDURE IF EXISTS add_col_if_missing;
