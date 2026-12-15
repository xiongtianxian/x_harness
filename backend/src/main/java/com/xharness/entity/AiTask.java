package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

import com.xharness.dto.AgentBrief;

@Data
public class AiTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sessionId;
    private Long projectId;
    private Long assignerId;
    private Long assigneeId;
    private String prompt;
    /** QUEUED / RUNNING / DONE / FAILED / CANCELLED */
    private String status;
    private String branchName;
    private String worktreePath;
    private String resultRef;
    /** 智能体最终回复正文（对话流展示） */
    private String resultText;
    /** 本轮参与的智能体 ID，逗号分隔，按协作顺序 */
    private String agentIds;
    /** SINGLE / TEAM */
    private String collabMode;
    /** 对话标题（任务描述摘要） */
    private String title;
    private String errorMsg;
    private Long durationMs;
    private Integer version;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;

    @TableField(exist = false)
    private String assigneeName;
    @TableField(exist = false)
    private String assignerName;
    @TableField(exist = false)
    private String projectName;
    /** 本轮参战智能体（简要） */
    @TableField(exist = false)
    private List<AgentBrief> agents;
    /** 每个智能体的执行阶段 */
    @TableField(exist = false)
    private List<TaskAgentRun> runs;
    /** 随消息发送的附件 */
    @TableField(exist = false)
    private List<TaskFile> files;
}
