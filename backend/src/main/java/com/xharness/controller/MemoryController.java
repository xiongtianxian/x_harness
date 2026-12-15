package com.xharness.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.Result;
import com.xharness.entity.Memory;
import com.xharness.entity.MemoryAudit;
import com.xharness.entity.MemoryConfig;
import com.xharness.entity.TaskMemory;
import com.xharness.security.AccessService;
import com.xharness.service.MemoryConfigService;
import com.xharness.service.MemoryService;
import com.xharness.service.TaskMemoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 记忆管理：项目共识记忆（提案-审核-版本-审计）+ 个人记忆 + 任务临时记忆。
 * <p>记忆只是辅助上下文，与需求契约冲突时以契约为准。
 */
@RestController
@RequestMapping("/memory")
@RequiredArgsConstructor
public class MemoryController {

    private final MemoryService memoryService;
    private final MemoryConfigService configService;
    private final TaskMemoryService taskMemoryService;
    private final AccessService access;

    /** 提交记忆提案（Agent / 用户） */
    @PostMapping("/proposal")
    public Result<Memory> proposal(@RequestBody Memory req) {
        return Result.ok(memoryService.proposal(req, access.currentPersonId()));
    }

    /** 分页查询：类型、项目、状态、标签、关键词、仅看冲突 */
    @GetMapping("/list")
    public Result<Page<Memory>> list(@RequestParam(required = false) String memoryType,
                                     @RequestParam(required = false) Long projectId,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String tag,
                                     @RequestParam(required = false) String keyword,
                                     @RequestParam(defaultValue = "false") boolean conflictOnly,
                                     @RequestParam(required = false) String sort,
                                     @RequestParam(defaultValue = "1") long current,
                                     @RequestParam(defaultValue = "10") long size) {
        return Result.ok(memoryService.page(memoryType, projectId, status, tag, keyword,
                conflictOnly, sort, current, size, access.currentPersonId()));
    }

    /** 审核：通过 / 驳回（可在审核前修改内容） */
    @PutMapping("/review/{id}")
    public Result<Void> review(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        boolean approve = Boolean.TRUE.equals(body.get("approve"));
        memoryService.review(id, approve,
                str(body.get("remark")), str(body.get("title")), str(body.get("content")), str(body.get("tags")),
                access.currentPersonId());
        return Result.ok();
    }

    /** 检索召回（调试页 / 外部 Agent 均可用） */
    @PostMapping("/retrieve")
    public Result<List<Map<String, Object>>> retrieve(@RequestBody Map<String, Object> body) {
        Long personId = access.currentPersonId();
        Long projectId = body.get("projectId") == null ? null : Long.valueOf(String.valueOf(body.get("projectId")));
        Long userId = body.get("userId") == null ? personId : Long.valueOf(String.valueOf(body.get("userId")));
        Integer topK = body.get("topK") == null ? null : Integer.valueOf(String.valueOf(body.get("topK")));
        boolean includePersonal = Boolean.TRUE.equals(body.get("includePersonal"));
        return Result.ok(memoryService.retrieve(projectId, userId, str(body.get("query")), topK,
                str(body.get("tagsFilter")), includePersonal, personId));
    }

    /** 详情 + 版本链 */
    @GetMapping("/detail/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.ok(memoryService.detail(id, access.currentPersonId()));
    }

    /** 修改记忆（生成新版本） */
    @PutMapping("/update/{id}")
    public Result<Memory> update(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return Result.ok(memoryService.update(id, body.get("title"), body.get("content"), body.get("tags"),
                body.get("refDoc"), access.currentPersonId()));
    }

    @PutMapping("/mark-invalid/{id}")
    public Result<Void> markInvalid(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        memoryService.markInvalid(id, body == null ? null : body.get("remark"), access.currentPersonId());
        return Result.ok();
    }

    @PutMapping("/archive/{id}")
    public Result<Void> archive(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        memoryService.archive(id, body == null ? null : body.get("remark"), access.currentPersonId());
        return Result.ok();
    }

    /** 人工核对后确认与契约不冲突，清除冲突标记（闭环） */
    @PutMapping("/conflict/{id}")
    public Result<Void> resolveConflict(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        memoryService.resolveConflict(id, body == null ? null : body.get("remark"), access.currentPersonId());
        return Result.ok();
    }

    @GetMapping("/audit/{memoryId}")
    public Result<List<MemoryAudit>> audit(@PathVariable Long memoryId) {
        return Result.ok(memoryService.audits(memoryId, access.currentPersonId()));
    }

    /** 看板统计 */
    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        return Result.ok(memoryService.stats(access.currentPersonId()));
    }

    /** 记忆运行配置（仅管理员） */
    @GetMapping("/config")
    public Result<MemoryConfig> config() {
        access.requireAdmin();
        return Result.ok(configService.get());
    }

    @PutMapping("/config")
    public Result<Void> updateConfig(@RequestBody Map<String, Object> body) {
        access.requireAdmin();
        Integer ttl = body.get("taskMemoryTtlDays") == null ? null
                : Integer.valueOf(String.valueOf(body.get("taskMemoryTtlDays")));
        Integer topK = body.get("recallTopK") == null ? null
                : Integer.valueOf(String.valueOf(body.get("recallTopK")));
        Boolean auto = body.get("autoApprove") == null ? null
                : Boolean.valueOf(String.valueOf(body.get("autoApprove")));
        configService.update(ttl, topK, auto);
        return Result.ok();
    }

    /** 删除自己的个人记忆 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        memoryService.deletePersonal(id, access.currentPersonId());
        return Result.ok();
    }

    // ==================== 任务临时记忆 ====================

    @PostMapping("/task")
    public Result<Void> appendTaskMemory(@RequestBody Map<String, Object> body) {
        Long taskId = body.get("taskId") == null ? null : Long.valueOf(String.valueOf(body.get("taskId")));
        Integer ttl = body.get("ttlDays") == null ? null : Integer.valueOf(String.valueOf(body.get("ttlDays")));
        taskMemoryService.append(taskId, str(body.get("content")), ttl, access.currentPersonId());
        return Result.ok();
    }

    @GetMapping("/task/{taskId}")
    public Result<List<TaskMemory>> taskMemories(@PathVariable Long taskId) {
        return Result.ok(taskMemoryService.list(taskId, access.currentPersonId()));
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
