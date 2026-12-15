package com.xharness.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.BizException;
import com.xharness.common.Result;
import com.xharness.dto.TaskCreateRequest;
import com.xharness.entity.AiTask;
import com.xharness.entity.AgentSession;
import com.xharness.entity.TaskLog;
import com.xharness.entity.TaskQuestion;
import com.xharness.monitor.SseService;
import com.xharness.scheduler.TaskDispatcher;
import com.xharness.security.AccessService;
import com.xharness.service.QuestionService;
import com.xharness.service.SessionService;
import com.xharness.service.TaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/tasks")
@RequiredArgsConstructor
public class TaskController {

    private final TaskService taskService;
    private final SseService sseService;
    private final TaskDispatcher dispatcher;
    private final AccessService access;
    private final SessionService sessionService;
    private final QuestionService questionService;

    @GetMapping("/page")
    public Result<Page<AiTask>> page(@RequestParam(required = false) Long projectId,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(defaultValue = "1") long current,
                                     @RequestParam(defaultValue = "10") long size) {
        return Result.ok(taskService.page(projectId, status, current, size, access.visibleProjectIds()));
    }

    @GetMapping("/by-session/{sessionId}")
    public Result<List<AiTask>> bySession(@PathVariable Long sessionId) {
        AgentSession session = sessionService.get(sessionId);
        access.requireProject(session.getProjectId());
        return Result.ok(taskService.listBySession(sessionId));
    }

    @GetMapping("/{id}")
    public Result<AiTask> get(@PathVariable Long id) {
        AiTask t = taskService.get(id);
        access.requireProject(t.getProjectId());
        return Result.ok(t);
    }

    @PostMapping
    public Result<AiTask> create(@RequestBody TaskCreateRequest req) {
        Long assignerId = currentPersonId();
        return Result.ok(taskService.create(assignerId, req));
    }

    @GetMapping("/{id}/logs")
    public Result<List<TaskLog>> logs(@PathVariable Long id) {
        access.requireProject(taskService.get(id).getProjectId());
        return Result.ok(taskService.logs(id));
    }

    @GetMapping(value = "/{id}/logs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter logStream(@PathVariable Long id) {
        access.requireProject(taskService.get(id).getProjectId());
        return sseService.subscribeTask(id);
    }

    @PostMapping("/{id}/cancel")
    public Result<Void> cancel(@PathVariable Long id) {
        AiTask t = taskService.get(id);
        access.requireProject(t.getProjectId());
        if ("RUNNING".equals(t.getStatus())) {
            // 通知执行线程中断（状态由执行线程最终落 CANCELLED）
            boolean signalled = dispatcher.cancelRunning(t.getSessionId());
            if (!signalled) {
                throw new BizException("运行中的任务无活跃执行线程，请稍后重试");
            }
            sseService.pushLog(id, "WARN", "已发送取消信号");
            return Result.ok();
        }
        taskService.cancel(id);
        return Result.ok();
    }

    @PostMapping("/{id}/retry")
    public Result<AiTask> retry(@PathVariable Long id) {
        access.requireProject(taskService.get(id).getProjectId());
        return Result.ok(taskService.retry(id));
    }

    /** 该任务的提问记录（含已答，用于页面恢复与回看） */
    @GetMapping("/{id}/questions")
    public Result<List<TaskQuestion>> questions(@PathVariable Long id) {
        access.requireProject(taskService.get(id).getProjectId());
        return Result.ok(questionService.listByTask(id));
    }

    /** 回答 Agent 中途提出的问题：optionIndex 与 text 二选一 */
    @PostMapping("/{id}/questions/{qid}/answer")
    public Result<Void> answer(@PathVariable Long id, @PathVariable Long qid,
                               @RequestBody Map<String, Object> body) {
        access.requireProject(taskService.get(id).getProjectId());
        Integer optionIndex = body.get("optionIndex") instanceof Number n ? n.intValue() : null;
        String text = body.get("text") == null ? null : String.valueOf(body.get("text"));
        if (!questionService.answer(id, qid, optionIndex, text)) {
            throw new BizException("该问题已失效（已答复、超时或任务已结束）");
        }
        return Result.ok();
    }

    private Long currentPersonId() {
        Object principal = SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return (Long) principal;
    }
}
