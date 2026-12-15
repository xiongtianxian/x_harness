package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 任务内单个智能体的执行阶段：记录模型、输出、耗时，用于对话流里的协作时间线 */
@Data
public class TaskAgentRun {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long taskId;
    private Long agentId;
    private String agentName;
    private String agentIcon;
    private String roleLabel;
    private String modelName;
    private String modelKey;
    /** 本阶段真实消耗（执行器回传）；null 表示未采集，不要当成 0 */
    private Integer inputTokens;
    private Integer outputTokens;
    private BigDecimal costUsd;
    private Integer numTurns;
    /** 底层 Agent 会话 ID，便于到执行侧溯源 */
    private String orcaSessionId;
    private Integer ord;
    /** 第几次尝试：任务重试时递增，前端只展示最新一轮阶段 */
    private Integer attempt;
    /** PENDING / RUNNING / DONE / FAILED */
    private String status;
    private String output;
    private String errorMsg;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
