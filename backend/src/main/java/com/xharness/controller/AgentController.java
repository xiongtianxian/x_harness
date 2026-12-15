package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.dto.AgentDetail;
import com.xharness.security.AccessService;
import com.xharness.service.AgentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 智能体管理：提示词 + 模型 + MCP + 内置工具。
 * <p>
 * 可见性：平台内置智能体全员可见；用户自建的智能体仅本人可见。
 * 编辑权：内置智能体管理员可改、普通用户只读；私有智能体只有本人可改。
 */
@RestController
@RequestMapping("/agents")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;
    private final AccessService access;

    @GetMapping
    public Result<List<AgentDetail>> list() {
        return Result.ok(agentService.list(access.currentPersonId()));
    }

    @GetMapping("/{id}")
    public Result<AgentDetail> get(@PathVariable Long id) {
        return Result.ok(agentService.get(id, access.currentPersonId()));
    }

    @PostMapping
    public Result<Long> create(@RequestBody AgentDetail req) {
        return Result.ok(agentService.create(req, access.currentPersonId()));
    }

    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody AgentDetail req) {
        agentService.update(id, req, access.currentPersonId());
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        agentService.delete(id, access.currentPersonId());
        return Result.ok();
    }
}
