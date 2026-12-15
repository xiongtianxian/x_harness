-- v18：会话唯一维度改为「一人 × 一项目 × 一条个人分支」
-- 同一人员在同一项目下允许按不同分支开多个会话；同分支仍只允许一个 ACTIVE 会话。
ALTER TABLE agent_session DROP INDEX uk_session_project_person;

ALTER TABLE agent_session
  ADD UNIQUE KEY uk_session_person_branch (project_id, person_id, branch_name);
