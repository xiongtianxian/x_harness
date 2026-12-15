package com.xharness.dto;

import com.xharness.entity.McpServer;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 智能体完整视图：提示词 + 模型 + MCP + 内置工具 */
@Data
public class AgentDetail {
    private Long id;
    private String name;
    private String description;
    private String icon;
    private String systemPrompt;

    private Long modelId;
    private String modelName;
    private String modelKey;
    private String modelProvider;
    /** 绑定模型的 API Key 是否已在密钥库中配置 */
    private Boolean keyConfigured;
    /** 1 内置 / 0 自定义 */
    private Integer builtin;
    /** 归属人；null 表示平台内置共享 */
    private Long ownerId;
    /** 当前登录人能否编辑：内置一律只读，私有的只有本人可改 */
    private Boolean editable;
    private Integer mcpCount;

    /** 逗号分隔原始值，如 read,edit,terminal */
    private String builtinTools;
    /** 解析后的内置工具清单 */
    private List<String> builtinToolList;

    private String runtime;
    private Integer status;
    private LocalDateTime updatedAt;

    private List<Long> mcpServerIds;
    private List<McpServer> mcpServers;

    /** 该智能体启用的技能 */
    private List<Long> skillIds;
    private List<com.xharness.entity.Skill> skills;
}
