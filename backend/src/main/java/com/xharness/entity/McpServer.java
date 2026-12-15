package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;

/** MCP Server 注册项，可被多个智能体复用 */
@Data
public class McpServer {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String description;
    /** STDIO / SSE / HTTP */
    private String type;
    private String command;
    /** 参数数组 JSON，如 ["-y","@playwright/mcp@latest"] */
    private String argsJson;
    /** SSE/HTTP 地址，支持 {projectId} 占位 */
    private String url;
    private String envJson;
    /** GLOBAL / PROJECT */
    private String scope;
    private Long projectId;
    private Integer builtin;
    private Integer status;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
}
