package com.xharness.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.Result;
import com.xharness.entity.McpSqlAudit;
import com.xharness.mapper.McpSqlAuditMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/audit")
@RequiredArgsConstructor
public class AuditController {

    private final McpSqlAuditMapper auditMapper;
    private final AccessService access;

    @GetMapping("/mcp")
    public Result<Page<McpSqlAudit>> mcpLogs(@RequestParam(required = false) Long projectId,
                                             @RequestParam(defaultValue = "1") long current,
                                             @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<McpSqlAudit> q = new LambdaQueryWrapper<>();
        q.eq(projectId != null, McpSqlAudit::getProjectId, projectId);
        java.util.List<Long> visible = access.visibleProjectIds();
        if (visible != null) {
            if (visible.isEmpty()) return Result.ok(new Page<>(current, size));
            q.in(McpSqlAudit::getProjectId, visible);
        }
        q.orderByDesc(McpSqlAudit::getId);
        return Result.ok(auditMapper.selectPage(new Page<>(current, size), q));
    }
}
