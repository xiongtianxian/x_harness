package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 站内通知 */
@Data
public class Notification {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** MEMORY_PENDING / MEMORY_APPROVED / MEMORY_REJECTED / TASK_DONE / TASK_FAILED */
    private String type;
    private String title;
    private String content;
    private String link;
    private Integer readFlag;
    private LocalDateTime createdAt;
}
