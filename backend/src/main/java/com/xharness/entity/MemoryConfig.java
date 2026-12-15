package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 记忆运行配置（单行，id=1） */
@Data
public class MemoryConfig {
    @TableId(type = IdType.INPUT)
    private Integer id;
    /** 任务临时记忆保留天数 */
    private Integer taskMemoryTtlDays;
    /** 默认召回条数 */
    private Integer recallTopK;
    /** 1=项目记忆提案自动通过（保留审计） */
    private Integer autoApprove;
    private LocalDateTime updatedAt;
}
