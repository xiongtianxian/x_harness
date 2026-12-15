package com.xharness.dto;

import lombok.Data;

/**
 * 智能体简要视图：用于对话窗口里展示「谁在干活、用哪个模型、Key 是否就绪」。
 */
@Data
public class AgentBrief {
    private Long id;
    private String name;
    private String icon;
    private String description;
    private Long modelId;
    private String modelName;
    private String modelKey;
    /** 该智能体绑定的模型是否已配置 API Key */
    private Boolean keyConfigured;
    /** LEAD / MEMBER */
    private String role;
    /** 主控 / 执行 / 审查 */
    private String roleLabel;
    private Integer ord;
    private Integer mcpCount;
    private Integer builtin;
    /** 归属人；null 表示平台内置 */
    private Long ownerId;
}
