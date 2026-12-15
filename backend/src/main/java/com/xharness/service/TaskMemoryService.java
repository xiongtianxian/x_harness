package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.AiTask;
import com.xharness.entity.TaskMemory;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.TaskMemoryMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 任务临时记忆：任务内可见，默认 30 天过期自动清理 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskMemoryService {

    private final TaskMemoryMapper taskMemoryMapper;
    private final AiTaskMapper taskMapper;
    private final AccessService access;
    private final HarnessProperties props;
    private final MemoryConfigService configService;

    public void append(Long taskId, String content, Integer ttlDays, Long operatorId) {
        if (taskId == null || !StringUtils.hasText(content)) throw new BizException("taskId 与 content 不能为空");
        AiTask task = taskMapper.selectById(taskId);
        if (task == null) throw new BizException("任务不存在");
        requireTaskAccess(task, operatorId);
        TaskMemory m = new TaskMemory();
        m.setTaskId(taskId);
        m.setUserId(operatorId);
        m.setProjectId(task.getProjectId());
        m.setContent(content);
        int days = ttlDays == null ? configService.ttlDays() : Math.max(1, ttlDays);
        m.setExpireAt(LocalDateTime.now().plusDays(days));
        taskMemoryMapper.insert(m);
    }

    /**
     * 执行器内部写入任务过程记忆（不做任务访问校验）。
     * 内容会被截断，保持轻量：任务记忆是过程线索，不是第二套知识库。
     */
    public void appendInternal(Long taskId, Long userId, Long projectId, String content) {
        if (taskId == null || !StringUtils.hasText(content)) return;
        TaskMemory m = new TaskMemory();
        m.setTaskId(taskId);
        m.setUserId(userId);
        m.setProjectId(projectId);
        m.setContent(clamp(content));
        m.setExpireAt(LocalDateTime.now().plusDays(Math.max(1, configService.ttlDays())));
        taskMemoryMapper.insert(m);
    }

    /**
     * 找可复用结果的历史任务：问题高度相似（默认 ≥0.9）、最近窗口内完成、有结论。
     * 调用方还需确认代码自那次任务后没有变化，才能直接复用。
     */
    public AiTask findReusable(Long projectId, String prompt, Long excludeTaskId,
                               long windowMinutes, double threshold) {
        if (projectId == null || !StringUtils.hasText(prompt)) return null;
        Set<String> base = bigrams(prompt);
        if (base.isEmpty()) return null;
        LocalDateTime since = LocalDateTime.now().minusMinutes(Math.max(1, windowMinutes));
        List<AiTask> done = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getProjectId, projectId)
                .eq(AiTask::getStatus, "DONE")
                .ge(AiTask::getFinishedAt, since)
                .ne(excludeTaskId != null, AiTask::getId, excludeTaskId)
                .orderByDesc(AiTask::getId)
                .last("limit 50"));
        AiTask best = null;
        double bestScore = 0;
        for (AiTask t : done) {
            if (!StringUtils.hasText(t.getPrompt()) || !StringUtils.hasText(t.getResultText())) continue;
            // 只复用原始执行结果，避免复用链（reuse# 来源的任务不再被再次复用）
            if (t.getResultRef() != null && t.getResultRef().startsWith("reuse#")) continue;
            double s = dice(base, bigrams(t.getPrompt()));
            if (s > bestScore) {
                bestScore = s;
                best = t;
            }
        }
        return best != null && bestScore >= threshold ? best : null;
    }

    /** 中英文统一按 2-gram 切分，用于任务描述相似度比较 */
    static Set<String> bigrams(String s) {
        Set<String> set = new HashSet<>();
        if (s == null) return set;
        String t = s.toLowerCase().replaceAll("\\s+", " ").trim();
        for (int i = 0; i + 1 < t.length(); i++) {
            String bg = t.substring(i, i + 2);
            if (bg.isBlank()) continue;
            set.add(bg);
        }
        return set;
    }

    /** Dice 系数：2|A∩B| / (|A|+|B|)，0~1，越大越相似 */
    static double dice(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int inter = 0;
        for (String x : a) {
            if (b.contains(x)) inter++;
        }
        return (2.0 * inter) / (a.size() + b.size());
    }

    private String clamp(String s) {
        String t = s.trim();
        return t.length() <= 1000 ? t : t.substring(0, 1000) + "…";
    }

    public List<TaskMemory> list(Long taskId, Long viewerId) {
        AiTask task = taskMapper.selectById(taskId);
        if (task == null) throw new BizException("任务不存在");
        requireTaskAccess(task, viewerId);
        return taskMemoryMapper.selectList(new LambdaQueryWrapper<TaskMemory>()
                .eq(TaskMemory::getTaskId, taskId)
                .orderByAsc(TaskMemory::getId));
    }

    /** 定时清理过期任务记忆（每小时） */
    @Scheduled(fixedDelay = 3600_000L, initialDelay = 60_000L)
    public void cleanupExpired() {
        int n = taskMemoryMapper.delete(new LambdaQueryWrapper<TaskMemory>()
                .lt(TaskMemory::getExpireAt, LocalDateTime.now()));
        if (n > 0) log.info("已清理过期任务临时记忆 {} 条", n);
    }

    private void requireTaskAccess(AiTask task, Long personId) {
        if (access.isAdmin(personId) || access.isLeader(personId)) return;
        if (personId.equals(task.getAssignerId()) || personId.equals(task.getAssigneeId())) return;
        if (access.canAccess(personId, task.getProjectId())) return;
        throw new BizException(403, "无权访问该任务的记忆");
    }
}
