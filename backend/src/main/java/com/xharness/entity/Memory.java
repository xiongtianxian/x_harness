package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 记忆：TASK 任务临时 / PROJECT 项目共识 / PERSONAL 个人。
 * <p>记忆只是辅助上下文，与需求契约冲突时以契约为准。
 */
@Data
public class Memory {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long projectId;
    private Long userId;
    /** TASK / PROJECT / PERSONAL */
    private String memoryType;
    private String title;
    private String content;
    /** 关联文档路径（如 docs/auth.md）：记忆只存结论，正文在 Git 文档里 */
    private String refDoc;
    /** 逗号分隔：架构,数据库,权限 */
    private String tags;
    /** PENDING / APPROVED / REJECTED / ARCHIVED / INVALID */
    private String status;
    /** AGENT / MANUAL */
    private String sourceType;
    private Long sourceTaskId;
    private Integer version;
    /** 上一版本 id */
    private Long prevMemoryId;
    private String rejectReason;
    /** 1=与 docs 契约可能冲突 */
    private Integer conflictFlag;
    private String conflictNote;
    /** 被召回次数 / 最近一次召回时间 */
    private Integer recallCount;
    private java.time.LocalDateTime lastRecalledAt;
    private Integer isDeleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
