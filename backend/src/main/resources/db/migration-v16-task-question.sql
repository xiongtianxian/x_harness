-- v16：任务执行中途「AI 提问 → 用户选择」
-- 问题落库，保证页面刷新 / SSE 断线后仍能恢复未决问题，并留存审计轨迹。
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
