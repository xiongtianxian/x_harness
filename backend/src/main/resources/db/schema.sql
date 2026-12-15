-- X-Harness 平台数据库 schema (MySQL 8)
-- 定稿模型：控制面/执行面分离、按人分分支串行、每人独立 GitLab 令牌、内置 MySQL MCP

CREATE DATABASE IF NOT EXISTS x_harness DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE x_harness;

-- 人员：真实员工 + 虚拟员工统一存储，kind 区分
CREATE TABLE IF NOT EXISTS person (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
  name VARCHAR(64) NOT NULL COMMENT '姓名/显示名',
  kind VARCHAR(10) NOT NULL COMMENT 'REAL真实员工 / VIRTUAL虚拟员工',
  agent_id BIGINT COMMENT '虚拟员工绑定的 Agent',
  username VARCHAR(64) UNIQUE COMMENT '真实员工登录名',
  password_hash VARCHAR(128) COMMENT '登录密码(BCrypt)',
  gitlab_user VARCHAR(64) COMMENT '对应 GitLab 用户名',
  gitlab_token_ref VARCHAR(64) COMMENT 'GitLab token 在密钥库中的引用(非明文)',
  account_ref VARCHAR(64) COMMENT 'Agent 订阅账户引用',
  status TINYINT DEFAULT 1 COMMENT '1启用 0停用',
  leader TINYINT DEFAULT 0 COMMENT '1=项目负责人（可新建/编辑项目），0=普通成员',
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人员表';

-- 模型注册表
CREATE TABLE IF NOT EXISTS model (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL COMMENT '显示名，如 DeepSeek-V3',
  provider VARCHAR(64) NOT NULL COMMENT '服务商，如 DeepSeek',
  model_key VARCHAR(128) NOT NULL COMMENT 'provider/model，如 deepseek/deepseek-v4-pro',
  api_base VARCHAR(255) COMMENT 'OpenAI 兼容 base url',
  api_key_ref VARCHAR(64) COMMENT 'API Key 的密钥库引用，不存明文',
  builtin TINYINT DEFAULT 0 COMMENT '1内置 0用户添加',
  owner_id BIGINT COMMENT '归属人；NULL=系统模型（全员可见），非 NULL=个人模型（仅本人可见）',
  status TINYINT DEFAULT 1,
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模型注册表';

-- MCP Server 注册表
CREATE TABLE IF NOT EXISTS mcp_server (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL COMMENT 'MCP 名称',
  description VARCHAR(255),
  type VARCHAR(16) NOT NULL DEFAULT 'STDIO' COMMENT 'STDIO / SSE / HTTP',
  command VARCHAR(255) COMMENT 'STDIO 启动命令',
  args_json TEXT COMMENT 'STDIO 参数数组 JSON',
  url VARCHAR(255) COMMENT 'SSE/HTTP 地址，支持 {projectId} 占位',
  env_json TEXT COMMENT '环境变量 JSON',
  scope VARCHAR(16) DEFAULT 'GLOBAL' COMMENT 'GLOBAL / PROJECT',
  project_id BIGINT,
  builtin TINYINT DEFAULT 0,
  status TINYINT DEFAULT 1,
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MCP Server 注册表';

-- 智能体定义：提示词 + 模型 + MCP + 内置工具
CREATE TABLE IF NOT EXISTS agent (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL COMMENT '智能体名称',
  description VARCHAR(255) COMMENT '一句话描述',
  icon VARCHAR(16) COMMENT '图标（emoji 或简称）',
  builtin TINYINT DEFAULT 0 COMMENT '1平台内置 0用户自定义',
  owner_id BIGINT COMMENT '归属人；NULL=平台内置共享，非 NULL=仅本人可见',
  system_prompt TEXT COMMENT '系统提示词：角色、职责、产出规范',
  model_id BIGINT COMMENT '绑定模型',
  builtin_tools VARCHAR(255) COMMENT '内置工具，逗号分隔 read,edit,terminal,preview,web_search',
  runtime VARCHAR(16) DEFAULT 'ORCA' COMMENT '执行运行时 ORCA/CLI/API',
  cli VARCHAR(64) COMMENT 'runtime=CLI 时的命令，兼容保留',
  model VARCHAR(64) COMMENT '兼容保留：模型名',
  config_json TEXT COMMENT '扩展配置(JSON)',
  status TINYINT DEFAULT 1,
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体定义表';

-- 智能体与 MCP 关联
CREATE TABLE IF NOT EXISTS agent_mcp (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  agent_id BIGINT NOT NULL,
  mcp_server_id BIGINT NOT NULL,
  enabled TINYINT DEFAULT 1,
  UNIQUE KEY uk_agent_mcp (agent_id, mcp_server_id),
  KEY idx_am_agent (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体与 MCP 关联表';

-- 会话智能体团队：同一会话可挂 1..N 个智能体，按 ord 接力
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

-- 技能库（方法论包）
CREATE TABLE IF NOT EXISTS skill (
  id BIGINT NOT NULL AUTO_INCREMENT,
  key_name VARCHAR(64) NOT NULL COMMENT '英文标识，对应 ~/.orca/skills/<key_name>/SKILL.md',
  name VARCHAR(128) NOT NULL COMMENT '中文名',
  name_en VARCHAR(128) DEFAULT NULL,
  category VARCHAR(32) NOT NULL DEFAULT '通用' COMMENT '需求/研发/审查/测试/通用',
  description VARCHAR(512) DEFAULT NULL,
  usage_hint TEXT COMMENT '注入提示词的使用说明（何时用、怎么用）',
  source_repo VARCHAR(128) DEFAULT NULL COMMENT '来源仓库 owner/repo',
  source_path VARCHAR(255) DEFAULT NULL,
  source_url VARCHAR(512) DEFAULT NULL,
  content LONGTEXT COMMENT 'SKILL.md 全文，启用后会落到 ~/.orca/skills',
  builtin TINYINT DEFAULT 0,
  status TINYINT DEFAULT 1,
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_skill_key (key_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='技能库';

CREATE TABLE IF NOT EXISTS agent_skill (
  id BIGINT NOT NULL AUTO_INCREMENT,
  agent_id BIGINT NOT NULL,
  skill_id BIGINT NOT NULL,
  enabled TINYINT DEFAULT 1,
  ord INT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_agent_skill (agent_id, skill_id),
  KEY idx_agent (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体启用的技能';

-- 任务内智能体执行阶段（含 token 用量与重试轮次）
CREATE TABLE IF NOT EXISTS task_agent_run (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT NOT NULL,
  agent_id BIGINT,
  agent_name VARCHAR(64),
  agent_icon VARCHAR(16),
  role_label VARCHAR(32),
  model_name VARCHAR(64),
  model_key VARCHAR(128),
  input_tokens INT NULL COMMENT '本阶段输入 token',
  output_tokens INT NULL COMMENT '本阶段输出 token',
  cost_usd DECIMAL(12,6) NULL COMMENT '本阶段费用(美元)',
  num_turns INT NULL COMMENT '本阶段推理轮数',
  orca_session_id VARCHAR(64) NULL COMMENT '底层 Agent 会话 ID',
  ord INT DEFAULT 0,
  attempt INT NOT NULL DEFAULT 1 COMMENT '第几次尝试（任务重试时递增）',
  status VARCHAR(16) DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/DONE/FAILED',
  output MEDIUMTEXT,
  error_msg TEXT,
  started_at DATETIME,
  finished_at DATETIME,
  KEY idx_tar_task (task_id, ord),
  KEY idx_tar_finished (finished_at),
  KEY idx_tar_model (model_key),
  KEY idx_tar_agent (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务内智能体执行阶段';

-- 项目：私库 GitLab + 中心机工作目录 + 文档目录 + 业务库配置
CREATE TABLE IF NOT EXISTS project (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(128) NOT NULL COMMENT '项目名',
  repo_url VARCHAR(255) NOT NULL COMMENT 'GitLab 私库地址',
  work_dir VARCHAR(255) NOT NULL COMMENT '中心机 clone 根目录',
  default_branch VARCHAR(64) DEFAULT 'main',
  doc_path VARCHAR(128) DEFAULT 'docs/' COMMENT '文档归档目录',
  cred_ref VARCHAR(64) COMMENT '项目级 clone 凭据引用(可选)',
  db_url VARCHAR(255) COMMENT '业务库 JDBC URL',
  db_name VARCHAR(128) COMMENT '业务库名',
  db_user VARCHAR(64) COMMENT '业务库账号',
  db_cred_ref VARCHAR(64) COMMENT '业务库密码密钥库引用',
  db_mcp_enabled TINYINT DEFAULT 0 COMMENT '是否启用 MCP',
  status TINYINT DEFAULT 1,
  owner_id BIGINT COMMENT '项目创建人；负责人只看/只改自己创建的项目',
  deleted TINYINT DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目表';

-- 项目人员绑定：真实与虚拟员工均可绑定
CREATE TABLE IF NOT EXISTS project_member (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  person_id BIGINT NOT NULL,
  role VARCHAR(16) NOT NULL DEFAULT 'DEVELOPER' COMMENT 'OWNER/DEVELOPER/VIEWER',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_project_person (project_id, person_id),
  KEY idx_member_person (person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目人员关系表';

-- 会话：一人 x 一项目 x 一个个人分支 = 1:1:1，串行执行
CREATE TABLE IF NOT EXISTS agent_session (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  person_id BIGINT NOT NULL COMMENT '所属人员(真实/虚拟)',
  agent_id BIGINT COMMENT '本会话使用的 Agent(可覆盖虚拟员工默认)',
  branch_name VARCHAR(128) NOT NULL COMMENT '个人 Git 分支, 必填',
  worktree_path VARCHAR(255) COMMENT '中心机 worktree 路径',
  status VARCHAR(16) DEFAULT 'ACTIVE' COMMENT 'ACTIVE/CLOSED',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_session_person_branch (project_id, person_id, branch_name),
  KEY idx_session_branch (branch_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 会话表';

-- AI 任务：挂在会话下, 区分指派人与执行人, 状态机驱动
CREATE TABLE IF NOT EXISTS ai_task (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  assigner_id BIGINT NOT NULL COMMENT '指派人(真实员工)',
  assignee_id BIGINT NOT NULL COMMENT '执行人(虚拟/真实员工)',
  prompt TEXT NOT NULL COMMENT '任务描述',
  title VARCHAR(255) COMMENT '对话标题，取任务描述摘要',
  agent_ids VARCHAR(255) COMMENT '本轮参与的智能体ID，逗号分隔，按协作顺序',
  collab_mode VARCHAR(16) DEFAULT 'SINGLE' COMMENT 'SINGLE 单智能体 / TEAM 多智能体协作',
  status VARCHAR(16) NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/DONE/FAILED/CANCELLED',
  branch_name VARCHAR(128) COMMENT '执行时分支快照',
  worktree_path VARCHAR(255) COMMENT '执行时 worktree 快照',
  result_ref VARCHAR(512) COMMENT '产出物引用(commit/MR/文档路径)',
  result_text MEDIUMTEXT COMMENT '智能体最终回复正文，用于对话流展示',
  error_msg TEXT COMMENT '失败原因',
  duration_ms BIGINT COMMENT '执行耗时',
  version INT DEFAULT 0 COMMENT '乐观锁版本',
  started_at DATETIME COMMENT '开始时间',
  finished_at DATETIME COMMENT '结束时间',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_task_session_status (session_id, status),
  KEY idx_task_project_status (project_id, status),
  KEY idx_task_assignee (assignee_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 任务表';

-- 任务执行日志(持久化, 供历史查看)
CREATE TABLE IF NOT EXISTS task_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT NOT NULL,
  level VARCHAR(16) DEFAULT 'INFO',
  content TEXT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_log_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务执行日志表';

-- 任务执行中的待确认问题：Agent 不确定时提问，用户选择后继续执行
CREATE TABLE IF NOT EXISTS task_question (
  id            BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id       BIGINT NOT NULL,
  project_id    BIGINT NOT NULL,
  agent_id      BIGINT,
  agent_name    VARCHAR(64),
  question      TEXT NOT NULL,
  options_json  TEXT NOT NULL COMMENT '字符串数组 JSON',
  recommended   INT COMMENT '推荐项下标，从 0 开始',
  status        VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ANSWERED/EXPIRED/CANCELLED',
  answer_index  INT,
  answer_text   TEXT,
  asked_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  answered_at   DATETIME,
  KEY idx_q_task (task_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务执行中的待确认问题';

-- 聊天附件：粘贴图片 / 上传文件（本体存磁盘，这里只存元数据）
CREATE TABLE IF NOT EXISTS task_file (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id  BIGINT NOT NULL,
  person_id   BIGINT NOT NULL COMMENT '上传人',
  task_id     BIGINT COMMENT '绑定到哪个任务；NULL=已上传未发送',
  name        VARCHAR(255) NOT NULL COMMENT '原始文件名（已清洗）',
  path        VARCHAR(512) NOT NULL COMMENT '服务器存储绝对路径',
  mime        VARCHAR(128),
  size        BIGINT,
  created_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_file_task (task_id),
  KEY idx_file_person (person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='聊天附件';

-- 项目文档索引：文档落 GitLab, 此处存路径与版本便于检索
CREATE TABLE IF NOT EXISTS project_doc (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  task_id BIGINT,
  path VARCHAR(255) NOT NULL COMMENT '文档在仓库中的路径',
  version INT DEFAULT 1,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_doc_project (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目文档索引表';

-- 记忆主表（TASK 临时 / PROJECT 项目共识 / PERSONAL 个人）
CREATE TABLE IF NOT EXISTS memory (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  tenant_id BIGINT NOT NULL DEFAULT 1,
  project_id BIGINT NULL,
  user_id BIGINT NOT NULL,
  memory_type VARCHAR(20) NOT NULL,
  title VARCHAR(255) NOT NULL,
  content TEXT NOT NULL,
  ref_doc VARCHAR(255) COMMENT '关联文档路径，记忆只存结论，正文在 Git',
  tags VARCHAR(500),
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  source_type VARCHAR(30),
  source_task_id BIGINT,
  version INT NOT NULL DEFAULT 1,
  prev_memory_id BIGINT,
  reject_reason TEXT,
  conflict_flag TINYINT NOT NULL DEFAULT 0,
  conflict_note VARCHAR(500),
  recall_count INT NOT NULL DEFAULT 0 COMMENT '被召回次数',
  last_recalled_at DATETIME NULL COMMENT '最近一次召回时间',
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_memory_project (project_id),
  KEY idx_memory_user (user_id),
  KEY idx_memory_status (status),
  KEY idx_memory_type (memory_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记忆主表';

CREATE TABLE IF NOT EXISTS memory_audit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  memory_id BIGINT NOT NULL,
  operator_user_id BIGINT NOT NULL,
  action VARCHAR(30) NOT NULL,
  remark TEXT,
  snapshot TEXT NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_audit_memory (memory_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记忆审计日志';

CREATE TABLE IF NOT EXISTS task_memory (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  project_id BIGINT,
  content TEXT NOT NULL,
  expire_at DATETIME,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_tm_task (task_id),
  KEY idx_tm_expire (expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务临时记忆（MySQL 版）';

-- 记忆运行配置（单行）
CREATE TABLE IF NOT EXISTS memory_config (
  id INT PRIMARY KEY,
  task_memory_ttl_days INT NOT NULL DEFAULT 30,
  recall_top_k INT NOT NULL DEFAULT 5,
  auto_approve TINYINT NOT NULL DEFAULT 0 COMMENT '1=项目记忆提案自动通过（保留审计）',
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记忆运行配置（单行）';

INSERT IGNORE INTO memory_config(id) VALUES (1);

CREATE TABLE IF NOT EXISTS project_contract (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  title VARCHAR(128) NOT NULL,
  content TEXT NOT NULL,
  version INT NOT NULL DEFAULT 1,
  prev_contract_id BIGINT,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_contract_project (project_id),
  KEY idx_contract_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目需求契约（版本化）';

CREATE TABLE IF NOT EXISTS notification (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  type VARCHAR(30) NOT NULL,
  title VARCHAR(200) NOT NULL,
  content VARCHAR(500),
  link VARCHAR(200),
  read_flag TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_notify_user (user_id, read_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内通知';

-- MCP SQL 审计日志
CREATE TABLE IF NOT EXISTS mcp_sql_audit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  task_id BIGINT,
  actor_id BIGINT COMMENT '执行人',
  sql_text TEXT,
  affected_rows INT DEFAULT 0,
  success TINYINT DEFAULT 1,
  error_msg VARCHAR(512),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  KEY idx_audit_project (project_id),
  KEY idx_audit_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MCP SQL 审计日志表';

-- 任务经验卡（机器沉淀的问答结论+实体+证据，统一召回）
CREATE TABLE IF NOT EXISTS project_experience (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  session_id BIGINT NULL,
  source_task_id BIGINT NULL,
  kind VARCHAR(16) NOT NULL DEFAULT 'ANSWER' COMMENT 'ANSWER/RULE/PITFALL',
  question TEXT NOT NULL COMMENT '原始问题',
  entities VARCHAR(1000) COMMENT '涉及实体（表名/类名，逗号分隔）',
  summary TEXT NOT NULL COMMENT '结论摘要',
  evidence TEXT COMMENT '已查看文件/搜索词等证据线索',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/STALE',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_pe_project (project_id),
  KEY idx_pe_session (session_id),
  KEY idx_pe_task (source_task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务经验卡';

-- 项目实体别名表（中文业务名 -> 表名/类名）
CREATE TABLE IF NOT EXISTS project_entity (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  alias VARCHAR(128) NOT NULL COMMENT '中文业务名/问题片段',
  target VARCHAR(1000) NOT NULL COMMENT '对应实体（表名/类名，逗号分隔）',
  source VARCHAR(16) NOT NULL DEFAULT 'EXPERIENCE' COMMENT 'EXPERIENCE/CODE/DOC',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_entity_project_alias (project_id, alias)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目实体别名表';

-- 初始模型（内置）
INSERT INTO model (id, name, provider, model_key, api_base, builtin, status) VALUES
(1, 'DeepSeek-V4-Pro', 'DeepSeek', 'deepseek/deepseek-v4-pro', 'https://api.deepseek.com', 1, 1),
(2, 'GLM-4.6', '智谱 AI', 'zhipu/glm-4.6', 'https://open.bigmodel.cn/api/paas/v4', 1, 1),
(3, 'Kimi-K2', 'Moonshot', 'moonshot/kimi-k2-0905-preview', 'https://api.moonshot.cn/v1', 1, 1),
(4, 'Qwen3-Coder', '阿里云百炼', 'dashscope/qwen3-coder-plus', 'https://dashscope.aliyuncs.com/compatible-mode/v1', 1, 1)
ON DUPLICATE KEY UPDATE name=VALUES(name);

-- 内置 MCP：平台 MySQL（{projectId} 运行时替换）
INSERT INTO mcp_server (id, name, description, type, url, scope, builtin, status) VALUES
(1, 'mysql', '平台内置 MySQL MCP，按项目隔离，可读写并审计', 'SSE', 'http://localhost:8080/api/mcp/{projectId}/sse', 'GLOBAL', 1, 1)
ON DUPLICATE KEY UPDATE name=VALUES(name);

-- 初始智能体：提示词 + 模型 + MCP + 内置工具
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
ON DUPLICATE KEY UPDATE name=VALUES(name);

-- 智能体与 MCP 关联：默认都挂平台 mysql
INSERT INTO agent_mcp (agent_id, mcp_server_id, enabled) VALUES (1, 1, 1), (2, 1, 1), (3, 1, 1)
ON DUPLICATE KEY UPDATE enabled=VALUES(enabled);
