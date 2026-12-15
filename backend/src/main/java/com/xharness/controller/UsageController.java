package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.dto.UsageReport;
import com.xharness.security.AccessService;
import com.xharness.service.UsageService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

/**
 * 用量统计。
 * <p>
 * 权限模型：/my 只能看自己（personId 从 JWT 取，不接受前端传入，避免越权）；
 * /overview 仅管理员，用于查看全员消耗。
 */
@RestController
@RequestMapping("/usage")
@RequiredArgsConstructor
public class UsageController {

    private final UsageService usageService;
    private final AccessService access;

    /** 我的用量：按模型拆解 */
    @GetMapping("/my")
    public Result<UsageReport> my(@RequestParam(required = false) Integer days) {
        Long personId = access.currentPersonId();
        return Result.ok(usageService.mine(personId, startOf(days), null));
    }

    /** 全平台用量：按人 + 模型拆解（仅管理员） */
    @GetMapping("/overview")
    public Result<UsageReport> overview(@RequestParam(required = false) Integer days) {
        access.requireAdmin();
        return Result.ok(usageService.all(startOf(days), null));
    }

    /** 是否管理员，前端据此决定显示「全平台」页签 */
    @GetMapping("/scope")
    public Result<Boolean> scope() {
        return Result.ok(access.isAdmin());
    }

    /** days=0 或空 → 不限时间；否则取「近 N 天」起点 */
    private LocalDateTime startOf(Integer days) {
        if (days == null || days <= 0) return null;
        return LocalDateTime.now().minusDays(days);
    }
}
