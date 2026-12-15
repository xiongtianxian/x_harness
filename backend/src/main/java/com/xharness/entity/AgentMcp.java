package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

/** 智能体与 MCP 的关联 */
@Data
public class AgentMcp {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long agentId;
    private Long mcpServerId;
    private Integer enabled;
}
