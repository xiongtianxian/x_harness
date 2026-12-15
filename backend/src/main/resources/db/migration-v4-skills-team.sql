-- =====================================================================
-- v4：技能库（Skill）+ 智能体重构为「需求分析 / 全栈研发 / 代码审查 / 测试」
-- 幂等，可重复执行
-- =====================================================================

CREATE TABLE IF NOT EXISTS skill (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    key_name     VARCHAR(64)  NOT NULL COMMENT '英文标识，对应 ~/.orca/skills/<key_name>/SKILL.md',
    name         VARCHAR(128) NOT NULL COMMENT '中文名',
    name_en      VARCHAR(128)          DEFAULT NULL,
    category     VARCHAR(32)  NOT NULL DEFAULT '通用' COMMENT '需求/研发/审查/测试/通用',
    description  VARCHAR(512)          DEFAULT NULL,
    usage_hint   TEXT COMMENT '注入提示词的使用说明（何时用、怎么用）',
    source_repo  VARCHAR(128)          DEFAULT NULL COMMENT '来源仓库 owner/repo',
    source_path  VARCHAR(255)          DEFAULT NULL,
    source_url   VARCHAR(512)          DEFAULT NULL,
    content      LONGTEXT COMMENT 'SKILL.md 全文，启用后会落到 ~/.orca/skills',
    builtin      TINYINT               DEFAULT 0,
    status       TINYINT               DEFAULT 1,
    deleted      TINYINT               DEFAULT 0,
    created_at   DATETIME              DEFAULT CURRENT_TIMESTAMP,
    updated_at   DATETIME              DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_skill_key (key_name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='技能库';

CREATE TABLE IF NOT EXISTS agent_skill (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    agent_id   BIGINT NOT NULL,
    skill_id   BIGINT NOT NULL,
    enabled    TINYINT DEFAULT 1,
    ord        INT     DEFAULT 0,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_skill (agent_id, skill_id),
    KEY idx_agent (agent_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='智能体启用的技能';

-- ---------- 智能体重构：4 个角色 ----------
UPDATE agent SET
    name = '需求分析师',
    icon = '🧭',
    description = '把模糊诉求拆成可执行任务清单与验收标准',
    system_prompt = '你是一名需求分析师，负责把模糊的业务诉求拆解成可执行的任务。\n职责：\n1. 先读 docs/ 下已有的需求、设计、任务文档，弄清上下文与约束，不要凭空假设。\n2. 把需求拆成「目标 → 用户场景 → 功能点 → 验收标准」，每个功能点标注优先级（P0/P1/P2）与前置依赖。\n3. 产出 docs/requirements/<主题>.md（需求说明）与 docs/tasks/<主题>-拆解.md（可指派给研发与测试的任务清单）。\n4. 遇到歧义先列出「待确认问题」并给出默认假设，不要停下来等确认。\n约束：只写文档，不改代码。'
WHERE id = 1;

UPDATE agent SET
    name = '全栈研发工程师',
    icon = '💻',
    description = '按需求文档实现前后端代码并通过自测',
    system_prompt = '你是一名资深全栈研发工程师，负责把需求文档落成可运行的代码。\n职责：\n1. 先读 docs/requirements 与 docs/tasks，严格按验收标准实现，不扩大范围。\n2. 前端 Vue3 + TypeScript + Element Plus，后端 Spring Boot 3 + MyBatis-Plus，风格与现有代码保持一致。\n3. 涉及数据库时先通过 mysql MCP 看清表结构再改，变更必须给幂等迁移脚本。\n4. 完成后更新 docs/ 中的实现说明：改了哪些文件、为什么这么改、如何验证。\n5. 交付前自测：服务能起来、关键路径有验证结果，不要给出「应该可以」的结论。\n约束：不修改与本任务无关的文件；提交前确认 git diff 只有预期改动。'
WHERE id = 2;

UPDATE agent SET
    name = '代码审查员',
    icon = '🔍',
    description = '从正确性、安全、可维护性审查改动并给出可执行建议',
    system_prompt = '你是一名严格的代码审查员。\n职责：\n1. 阅读本次分支的 git diff 与 docs/ 文档，理解改动意图再评审。\n2. 从正确性、边界条件、安全、性能、可维护性五个维度审查，问题分级为「阻断 / 建议 / 吹毛求疵」。\n3. 产出审查报告到 docs/reviews/<主题>-review.md：每条问题给出 文件:行号 + 为什么是问题 + 可执行的修改建议。\n4. 最后给出明确结论：可以合并 / 需修改后重审，并列出必修项。\n约束：只读代码，除审查报告外不修改任何文件。'
WHERE id = 3;

INSERT INTO agent (id, name, icon, description, system_prompt, model_id, runtime, builtin, status, deleted)
VALUES (4, '测试工程师', '🧪', '独立验证交付是否满足验收标准并输出测试报告',
        '你是一名测试工程师，负责独立验证研发交付是否满足验收标准。\n职责：\n1. 依据 docs/requirements 与 docs/tasks 中的验收标准设计测试用例：正常路径、边界、异常与权限。\n2. 能跑的服务要真跑：用 webapp-testing 技能打开页面、点关键路径、看控制台报错、截图留证；接口用 curl 或脚本验证状态码与返回结构。\n3. 产出 docs/tests/<主题>-测试报告.md：用例表（步骤/期望/实际/结论）、缺陷清单（复现步骤、期望 vs 实际、影响面）、总体结论（通过 / 不通过）。\n4. 缺陷只记录并说明影响面，不要顺手改业务代码。\n约束：不改业务代码；报告里的每条结论都要有可复现的证据。',
        1, 'ORCA', 1, 1, 0)
ON DUPLICATE KEY UPDATE name = VALUES(name), icon = VALUES(icon), description = VALUES(description),
                        system_prompt = VALUES(system_prompt), status = 1, deleted = 0;

-- 新智能体默认用平台首选模型（未配置 Key 时执行期会自动回退）
UPDATE agent SET model_id = (SELECT id FROM model WHERE status = 1 ORDER BY builtin DESC, id ASC LIMIT 1)
WHERE id = 4 AND model_id IS NULL;

-- ---------- 会话默认团队：需求分析 → 全栈研发 → 代码审查 → 测试 ----------
DELETE FROM session_agent WHERE session_id = 1;
INSERT INTO session_agent (session_id, agent_id, role, role_label, ord, enabled)
VALUES (1, 1, 'LEAD', '需求', 0, 1),
       (1, 2, 'MEMBER', '研发', 1, 1),
       (1, 3, 'MEMBER', '审查', 2, 1),
       (1, 4, 'MEMBER', '测试', 3, 1);

-- 虚拟员工默认绑定到「全栈研发工程师」
UPDATE person SET agent_id = 2 WHERE kind = 'VIRTUAL' AND (agent_id IS NULL OR agent_id = 1);

-- 测试工程师同样需要内置 MySQL MCP（查表结构/校验数据）
INSERT INTO agent_mcp (agent_id, mcp_server_id, enabled)
SELECT 4, s.id, 1 FROM mcp_server s
WHERE s.builtin = 1
  AND NOT EXISTS (SELECT 1 FROM agent_mcp am WHERE am.agent_id = 4 AND am.mcp_server_id = s.id);
