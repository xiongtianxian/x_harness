package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class TaskLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long taskId;
    private String level;
    private String content;
    private LocalDateTime createdAt;
}
