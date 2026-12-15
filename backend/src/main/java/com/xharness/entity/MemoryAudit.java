package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 记忆审计：每次创建/审核/编辑/失效/归档都留一条快照 */
@Data
public class MemoryAudit {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long memoryId;
    private Long operatorUserId;
    /** CREATE / REVIEW_PASS / REVIEW_REJECT / EDIT / INVALID / ARCHIVE */
    private String action;
    private String remark;
    /** 变更时的记忆快照 JSON */
    private String snapshot;
    private LocalDateTime createdAt;
}
