package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能体定义：提示词 + 模型 + MCP + 内置工具。
 * 与 Trae 的「智能体」概念一致 —— Agent 不是某个 CLI 程序，而是一套可复用的角色配置。
 */
@Data
public class Agent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String description;
    private String icon;
    /** 1 平台内置 / 0 用户自定义 */
    private Integer builtin;
    /** 归属人；NULL = 平台内置共享（全员可见），非 NULL = 仅本人可见 */
    private Long ownerId;
    /** 系统提示词：定义角色、职责、产出规范 */
    private String systemPrompt;
    /** 绑定的模型 id */
    private Long modelId;
    /** 内置工具，逗号分隔：read,edit,terminal,preview,web_search */
    private String builtinTools;
    /** 执行运行时：ORCA / CLI / API */
    private String runtime;
    /** runtime=CLI 时的命令，兼容保留 */
    private String cli;
    /** 兼容保留：模型名 */
    private String model;
    private String configJson;
    private Integer status;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
