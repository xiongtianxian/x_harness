package com.xharness.scheduler;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.xharness.entity.AiTask;
import com.xharness.entity.TaskAgentRun;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.TaskAgentRunMapper;
import com.xharness.monitor.SseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 服务重启后回收残留任务：
 * - RUNNING 任务的执行线程随上次进程退出而消失，重置为 FAILED 并标注原因，避免永久卡死。
 * - 同时把该任务下残留的 RUNNING 阶段置为 FAILED，否则对话流里的阶段会永远显示「执行中」。
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 10)
@RequiredArgsConstructor
public class StaleTaskRecovery implements CommandLineRunner {

    private final AiTaskMapper taskMapper;
    private final TaskAgentRunMapper runMapper;
    private final SseService sseService;

    @Override
    public void run(String... args) {
        List<AiTask> stale = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getStatus, "RUNNING"));
        if (stale.isEmpty()) return;
        log.warn("检测到 {} 个上次服务中断遗留的 RUNNING 任务，准备回收", stale.size());
        for (AiTask t : stale) {
            LambdaUpdateWrapper<AiTask> uw = new LambdaUpdateWrapper<AiTask>()
                    .eq(AiTask::getId, t.getId())
                    .eq(AiTask::getStatus, "RUNNING")
                    .set(AiTask::getStatus, "FAILED")
                    .set(AiTask::getErrorMsg, "服务重启导致任务中断")
                    .set(AiTask::getFinishedAt, LocalDateTime.now());
            if (t.getStartedAt() != null) {
                uw.set(AiTask::getDurationMs,
                        java.time.Duration.between(t.getStartedAt(), LocalDateTime.now()).toMillis());
            }
            taskMapper.update(null, uw);
            runMapper.update(null, new LambdaUpdateWrapper<TaskAgentRun>()
                    .eq(TaskAgentRun::getTaskId, t.getId())
                    .eq(TaskAgentRun::getStatus, "RUNNING")
                    .set(TaskAgentRun::getStatus, "FAILED")
                    .set(TaskAgentRun::getErrorMsg, "服务重启导致任务中断")
                    .set(TaskAgentRun::getFinishedAt, LocalDateTime.now()));
            sseService.pushLog(t.getId(), "ERROR", "服务重启，任务被中断回收");
            sseService.pushStatus(t.getId(), t.getProjectId(), "FAILED");
            log.info("已回收僵尸任务: {}", t.getId());
        }
    }
}
