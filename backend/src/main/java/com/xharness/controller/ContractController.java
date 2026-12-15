package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.entity.ProjectContract;
import com.xharness.security.AccessService;
import com.xharness.service.ContractService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 项目需求契约：成员可读，负责人/管理员可发布新版本 */
@RestController
@RequestMapping("/projects/{projectId}/contract")
@RequiredArgsConstructor
public class ContractController {

    private final ContractService contractService;
    private final AccessService access;

    @GetMapping
    public Result<Map<String, Object>> view(@PathVariable Long projectId) {
        return Result.ok(contractService.view(projectId, access.currentPersonId()));
    }

    @PostMapping
    public Result<ProjectContract> publish(@PathVariable Long projectId, @RequestBody Map<String, String> body) {
        return Result.ok(contractService.publish(projectId, body.get("title"), body.get("content"),
                access.currentPersonId()));
    }
}
