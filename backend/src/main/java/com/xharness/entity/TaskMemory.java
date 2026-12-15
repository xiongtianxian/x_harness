package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 任务临时记忆：任务内可见，到期自动清理 */
@Data
public class TaskMemory {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long taskId;
    private Long userId;
    private Long projectId;
    private String content;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
}
