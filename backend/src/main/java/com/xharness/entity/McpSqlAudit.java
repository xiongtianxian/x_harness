package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class McpSqlAudit {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private Long taskId;
    private Long actorId;
    private String sqlText;
    private Integer affectedRows;
    private Integer success;
    private String errorMsg;
    private LocalDateTime createdAt;
}
