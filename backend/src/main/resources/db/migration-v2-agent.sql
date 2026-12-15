-- X-Harness v2 迁移：智能体 = 提示词 + 模型 + MCP + 内置工具
-- 幂等执行：可重复跑，已存在的表/列会跳过
USE x_harness;

-- ============ 模型注册表 ============
CREATE TABLE IF NOT EXISTS model (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL COMMENT '显示名，如 DeepSeek-V3',
  provider VARCHAR(64) NOT NULL COMMENT '服务商，如 DeepSeek',
  model_key VARCHAR(128) NOT NULL COMMENT 'provider/model，如 deepseek/deepseek-v4-pro',
  api_base VARCHAR(255) COMMENT 'OpenAI 兼容 base url',
  api_key_ref VARCHAR(64) COMMENT 'API Key 的密钥库引用，不存明文',
  builtin TINYINT DEFAULT 0 COMMENT '1内置 0用户添加',
  status TINYINT DEFAULT 1,
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模型注册表';

-- ============ MCP Server 注册表 ============
CREATE TABLE IF NOT EXISTS mcp_server (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL COMMENT 'MCP 名称，注入 Agent 时使用',
  description VARCHAR(255),
  type VARCHAR(16) NOT NULL DEFAULT 'STDIO' COMMENT 'STDIO / SSE / HTTP',
  command VARCHAR(255) COMMENT 'STDIO 启动命令，如 npx',
  args_json TEXT COMMENT 'STDIO 参数数组 JSON',
  url VARCHAR(255) COMMENT 'SSE/HTTP 地址，支持 {projectId} 占位',
  env_json TEXT COMMENT '环境变量 JSON',
  scope VARCHAR(16) DEFAULT 'GLOBAL' COMMENT 'GLOBAL 全局 / PROJECT 项目级',
  project_id BIGINT COMMENT 'scope=PROJECT 时所属项目',
  builtin TINYINT DEFAULT 0 COMMENT '1平台内置',
  status TINYINT DEFAULT 1,
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MCP Server 注册表';

-- ============ Agent <-> MCP 关联 ============
CREATE TABLE IF NOT EXISTS agent_mcp (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  agent_id BIGINT NOT NULL,
  mcp_server_id BIGINT NOT NULL,
  enabled TINYINT DEFAULT 1,
  UNIQUE KEY uk_agent_mcp (agent_id, mcp_server_id),
  KEY idx_am_agent (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 与 MCP 关联表';

-- ============ agent 表扩展（幂等加列） ============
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

CALL add_col_if_missing('agent', 'description',   'description VARCHAR(255) COMMENT ''一句话描述'' AFTER name');
CALL add_col_if_missing('agent', 'icon',          'icon VARCHAR(16) COMMENT ''图标（emoji 或简称）'' AFTER description');
CALL add_col_if_missing('agent', 'system_prompt', 'system_prompt TEXT COMMENT ''系统提示词：定义角色、职责、产出规范'' AFTER icon');
CALL add_col_if_missing('agent', 'model_id',      'model_id BIGINT COMMENT ''绑定模型'' AFTER system_prompt');
CALL add_col_if_missing('agent', 'builtin_tools', 'builtin_tools VARCHAR(255) COMMENT ''内置工具，逗号分隔：read,edit,terminal,preview,web_search'' AFTER model_id');
CALL add_col_if_missing('agent', 'runtime',       'runtime VARCHAR(16) DEFAULT ''ORCA'' COMMENT ''执行运行时：ORCA/CLI/API'' AFTER builtin_tools');
CALL add_col_if_missing('agent', 'updated_at',    'updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP');

DROP PROCEDURE IF EXISTS add_col_if_missing;

-- ============ 内置 MCP：平台 MySQL ============
INSERT INTO mcp_server (id, name, description, type, command, args_json, url, scope, builtin, status)
SELECT 1, 'mysql', '平台内置 MySQL MCP，按项目隔离，可读写并审计', 'SSE', NULL, NULL,
       'http://localhost:8080/api/mcp/{projectId}/sse', 'GLOBAL', 1, 1
WHERE NOT EXISTS (SELECT 1 FROM mcp_server WHERE id = 1);

-- ============ 内置模型 ============
INSERT INTO model (id, name, provider, model_key, api_base, builtin, status)
SELECT 1, 'DeepSeek-V4-Pro', 'DeepSeek', 'deepseek/deepseek-v4-pro', 'https://api.deepseek.com', 1, 1
WHERE NOT EXISTS (SELECT 1 FROM model WHERE id = 1);
INSERT INTO model (id, name, provider, model_key, api_base, builtin, status)
SELECT 2, 'GLM-4.6', '智谱 AI', 'zhipu/glm-4.6', 'https://open.bigmodel.cn/api/paas/v4', 1, 1
WHERE NOT EXISTS (SELECT 1 FROM model WHERE id = 2);
INSERT INTO model (id, name, provider, model_key, api_base, builtin, status)
SELECT 3, 'Kimi-K2', 'Moonshot', 'moonshot/kimi-k2-0905-preview', 'https://api.moonshot.cn/v1', 1, 1
WHERE NOT EXISTS (SELECT 1 FROM model WHERE id = 3);
INSERT INTO model (id, name, provider, model_key, api_base, builtin, status)
SELECT 4, 'Qwen3-Coder', '阿里云百炼', 'dashscope/qwen3-coder-plus', 'https://dashscope.aliyuncs.com/compatible-mode/v1', 1, 1
WHERE NOT EXISTS (SELECT 1 FROM model WHERE id = 4);

-- ============ 内置智能体：提示词 + 模型 + MCP + 内置工具 ============
INSERT INTO agent (id, name, description, icon, system_prompt, model_id, builtin_tools, runtime) VALUES
(1, '全栈工程师', '按需求文档实现前后端代码并补全文档', '🧱',
 '你是一名资深全栈工程师。\n职责：\n1. 先阅读项目 docs/ 下已归档文档，理解业务上下文，不要凭空假设。\n2. 按任务要求实现代码，保持与现有代码风格一致。\n3. 涉及数据库时，通过 mysql MCP 先看清表结构再改动。\n4. 完成后把关键设计/变更写入 docs/ 下的 Markdown 文档，作为下一位同事的上下文。\n约束：只在当前工作分支内改动文件，禁止访问工作目录之外的路径。',
 1, 'read,edit,terminal,preview,web_search', 'ORCA'),
(2, '前端工程师', '负责 Vue3 页面开发与交互实现', '🎨',
 '你是一名前端工程师，精通 Vue3 + TypeScript + Element Plus。\n职责：\n1. 先读 docs/ 下的需求与设计文档。\n2. 实现页面与交互，注意与后端接口字段保持一致。\n3. 完成后更新 docs/ 中的前端说明文档。\n约束：只改前端目录，不要改后端代码。',
 1, 'read,edit,terminal,preview', 'ORCA'),
(3, '代码审查员', '只读审查代码与文档，产出审查报告', '🔍',
 '你是一名严格的代码审查员。\n职责：\n1. 阅读本次分支的变更与 docs/ 文档。\n2. 从正确性、边界条件、安全、可维护性四个维度审查。\n3. 产出审查报告到 docs/reviews/ 下，必须给出可执行的修改建议。\n约束：只读代码，除审查报告外不修改任何文件。',
 2, 'read,web_search', 'ORCA')
ON DUPLICATE KEY UPDATE
  name = VALUES(name), description = VALUES(description), icon = VALUES(icon),
  system_prompt = VALUES(system_prompt), model_id = VALUES(model_id),
  builtin_tools = VALUES(builtin_tools), runtime = VALUES(runtime);

-- ============ 智能体与 MCP 关联 ============
INSERT IGNORE INTO agent_mcp (agent_id, mcp_server_id, enabled) VALUES (1, 1, 1), (2, 1, 1), (3, 1, 1);
