package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.entity.McpServer;
import com.xharness.security.AccessService;
import com.xharness.service.McpRegistryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** MCP Server 管理：可被多个智能体复用（管理员与项目负责人可维护，普通用户只读） */
@RestController
@RequestMapping("/mcp-servers")
@RequiredArgsConstructor
public class McpServerController {

    private final McpRegistryService mcpServerService;
    private final AccessService access;

    @GetMapping
    public Result<List<McpServer>> list(@RequestParam(required = false) Long projectId) {
        return Result.ok(mcpServerService.list(projectId, access.currentPersonId()));
    }

    @PostMapping
    public Result<Void> create(@RequestBody McpServer s) {
        access.requireProjectManager();
        mcpServerService.create(s, access.currentPersonId());
        return Result.ok();
    }

    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody McpServer s) {
        access.requireProjectManager();
        s.setId(id);
        mcpServerService.update(s, access.currentPersonId());
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        access.requireProjectManager();
        mcpServerService.delete(id, access.currentPersonId());
        return Result.ok();
    }

    /** 连通性测试：用表单里的配置试连，不落库 */
    @PostMapping("/test")
    public Result<java.util.Map<String, Object>> test(@RequestBody McpServer s) {
        access.requireProjectManager();
        return Result.ok(mcpServerService.test(s));
    }
}
