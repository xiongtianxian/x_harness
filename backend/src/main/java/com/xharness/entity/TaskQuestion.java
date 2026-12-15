package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 任务执行中途 Agent 向用户提出的待确认问题 */
@Data
public class TaskQuestion {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long taskId;
    private Long projectId;
    private Long agentId;
    private String agentName;
    private String question;
    /** 选项数组 JSON */
    private String optionsJson;
    /** 推荐项下标，从 0 开始 */
    private Integer recommended;
    /** PENDING / ANSWERED / EXPIRED / CANCELLED */
    private String status;
    private Integer answerIndex;
    private String answerText;
    private LocalDateTime askedAt;
    private LocalDateTime answeredAt;

    /** 选项数组（出参用，不落库） */
    @TableField(exist = false)
    private List<String> options;
}
