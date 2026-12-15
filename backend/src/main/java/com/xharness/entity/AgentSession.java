package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

import com.xharness.dto.AgentBrief;

@Data
public class AgentSession {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private Long personId;
    private Long agentId;
    private String branchName;
    private String worktreePath;
    /** ACTIVE / CLOSED */
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableField(exist = false)
    private String personName;
    @TableField(exist = false)
    private String personKind;
    @TableField(exist = false)
    private String projectName;
    @TableField(exist = false)
    private Integer runningTasks;
    @TableField(exist = false)
    private Integer queuedTasks;
    /** 会话绑定的智能体团队（按协作顺序） */
    @TableField(exist = false)
    private List<AgentBrief> team;
    @TableField(exist = false)
    private Integer teamSize;
    /** 最近一条消息（对话列表预览） */
    @TableField(exist = false)
    private String lastPrompt;
    @TableField(exist = false)
    private String lastStatus;
    @TableField(exist = false)
    private LocalDateTime lastAt;
    @TableField(exist = false)
    private Integer taskCount;
}
