-- v17：聊天附件（粘贴图片 / 上传文件）
-- 文件本体存 {harness.file-dir}/{projectId}/...，本表只存元数据与归属。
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
