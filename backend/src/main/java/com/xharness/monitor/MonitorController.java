package com.xharness.monitor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.Result;
import com.xharness.entity.AiTask;
import com.xharness.entity.Person;
import com.xharness.entity.Project;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.PersonMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;

@RestController
@RequestMapping("/monitor")
@RequiredArgsConstructor
public class MonitorController {

    private final AiTaskMapper taskMapper;
    private final ProjectMapper projectMapper;
    private final PersonMapper personMapper;
    private final SseService sseService;
    private final AccessService access;
    private final com.xharness.config.HarnessProperties props;

    /** 当前执行器状态：前端据此展示在跑的是桩 / Orca / CLI */
    @GetMapping("/executor")
    public Result<Map<String, Object>> executor() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", props.getExecutor().getMode());
        m.put("orcaBin", props.getExecutor().getOrcaBin());
        m.put("orcaAgent", props.getExecutor().getOrcaAgent());
        m.put("timeoutSec", props.getExecutor().getTimeoutSec());
        return Result.ok(m);
    }

    /** 按项目分组的运行中/排队任务快照 */
    @GetMapping("/running")
    public Result<Map<String, Object>> running() {
        LambdaQueryWrapper<AiTask> q = new LambdaQueryWrapper<AiTask>()
                .in(AiTask::getStatus, List.of("RUNNING", "QUEUED"));
        java.util.List<Long> visible = access.visibleProjectIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("projects", new ArrayList<>());
                empty.put("runningCount", 0);
                empty.put("queuedCount", 0);
                empty.put("activeProjectCount", 0);
                return Result.ok(empty);
            }
            q.in(AiTask::getProjectId, visible);
        }
        List<AiTask> tasks = taskMapper.selectList(q.orderByAsc(AiTask::getStatus, AiTask::getId));

        Map<Long, Map<String, Object>> byProject = new LinkedHashMap<>();
        for (AiTask t : tasks) {
            Map<String, Object> group = byProject.computeIfAbsent(t.getProjectId(), pid -> {
                Map<String, Object> g = new LinkedHashMap<>();
                Project p = projectMapper.selectById(pid);
                g.put("projectId", pid);
                g.put("projectName", p == null ? "未知项目" : p.getName());
                g.put("tasks", new ArrayList<Map<String, Object>>());
                return g;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> list = (List<Map<String, Object>>) group.get("tasks");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", t.getId());
            item.put("prompt", t.getPrompt());
            item.put("status", t.getStatus());
            item.put("branchName", t.getBranchName());
            item.put("startedAt", t.getStartedAt());
            item.put("durationMs", t.getDurationMs());
            Person assignee = personMapper.selectById(t.getAssigneeId());
            item.put("assigneeName", assignee == null ? "未知" : assignee.getName());
            item.put("assigneeKind", assignee == null ? "未知" : assignee.getKind());
            list.add(item);
        }

        long runningCount = tasks.stream().filter(t -> "RUNNING".equals(t.getStatus())).count();
        long queuedCount = tasks.stream().filter(t -> "QUEUED".equals(t.getStatus())).count();

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("projects", new ArrayList<>(byProject.values()));
        resp.put("runningCount", runningCount);
        resp.put("queuedCount", queuedCount);
        resp.put("activeProjectCount", byProject.size());
        return Result.ok(resp);
    }

    /** 监控面板 SSE：任务状态变更事件 */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam(defaultValue = "default") String clientId) {
        return sseService.subscribeMonitor(clientId);
    }
}
