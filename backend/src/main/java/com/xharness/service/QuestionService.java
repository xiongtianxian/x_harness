package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.TaskQuestion;
import com.xharness.mapper.TaskQuestionMapper;
import com.xharness.monitor.SseService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 执行中途「AI 提问 → 用户选择」。
 * <p>
 * Agent 调用内置 MCP 工具 ask_user 时，这里落一条 PENDING 问题并通过 SSE 推给前端，
 * 挂起一个 CompletableFuture；用户作答 / 超时 / 任务取消三路唤醒它，把结果作为工具返回值回给模型。
 * <p>
 * 等待不阻塞 Tomcat 线程：调用方（McpController）用 DeferredResult 异步承接本方法的 future。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuestionService {

    private final TaskQuestionMapper questionMapper;
    private final SseService sseService;
    private final HarnessProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** questionId -> 挂起中的问题 */
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    /** taskId -> 累计等待用户时长（毫秒），执行器用它延长执行超时 */
    private final Map<Long, AtomicLong> waitedMs = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "harness-ask-timeout");
        t.setDaemon(true);
        return t;
    });

    /** 一次提问的结果：text 回给模型，answered 表示是否真的由用户作答 */
    public static class AskResult {
        private final String text;
        private final boolean answered;

        public AskResult(String text, boolean answered) {
            this.text = text;
            this.answered = answered;
        }

        public String getText() {
            return text;
        }

        public boolean isAnswered() {
            return answered;
        }
    }

    private static class Pending {
        final TaskQuestion row;
        final CompletableFuture<AskResult> future = new CompletableFuture<>();
        ScheduledFuture<?> timeoutTask;

        Pending(TaskQuestion row) {
            this.row = row;
        }
    }

    /** 提问（不阻塞）：返回的 future 在用户作答/超时/取消时完成 */
    public CompletableFuture<AskResult> askAsync(Long projectId, Long taskId, Long agentId, String agentName,
                                                 String question, List<String> options, Integer recommended) {
        if (!props.getAsk().isEnabled()) {
            return CompletableFuture.completedFuture(
                    new AskResult("当前未开启向用户提问的能力，请按你的最佳判断继续。", false));
        }
        if (taskId == null) {
            return CompletableFuture.completedFuture(
                    new AskResult("当前执行环境缺少任务上下文，无法向用户提问，请按最佳判断继续。", false));
        }
        // 同一任务同时只允许一个问题，避免刷屏
        for (Pending p : pending.values()) {
            if (p.row.getTaskId().equals(taskId)) {
                return CompletableFuture.completedFuture(
                        new AskResult("上一个问题尚未答复，请等待用户回复，不要重复提问。", false));
            }
        }

        TaskQuestion row = new TaskQuestion();
        row.setTaskId(taskId);
        row.setProjectId(projectId);
        row.setAgentId(agentId);
        row.setAgentName(agentName);
        row.setQuestion(question);
        try {
            row.setOptionsJson(objectMapper.writeValueAsString(options == null ? List.of() : options));
        } catch (Exception e) {
            row.setOptionsJson("[]");
        }
        row.setRecommended(recommended);
        row.setStatus("PENDING");
        row.setAskedAt(LocalDateTime.now());
        questionMapper.insert(row);

        Pending p = new Pending(row);
        pending.put(row.getId(), p);
        long timeoutSec = props.getAsk().getTimeoutSec();
        p.timeoutTask = scheduler.schedule(() -> expire(row.getId()), timeoutSec, TimeUnit.SECONDS);

        pushQuestion(row);
        long begin = System.currentTimeMillis();
        return p.future.whenComplete((r, e) -> {
            waitedMs.computeIfAbsent(taskId, k -> new AtomicLong())
                    .addAndGet(System.currentTimeMillis() - begin);
        });
    }

    /** 用户作答；返回 false 表示问题已失效（超时/已答/进程重启） */
    public boolean answer(Long taskId, Long questionId, Integer optionIndex, String text) {
        Pending p = pending.get(questionId);
        if (p == null || !p.row.getTaskId().equals(taskId)) return false;
        if (!"PENDING".equals(p.row.getStatus())) return false;

        String reply;
        List<String> options = parseOptions(p.row);
        boolean hasText = text != null && !text.isBlank();
        if (optionIndex != null) {
            if (optionIndex < 0 || optionIndex >= options.size()) return false;
            // 选项与补充说明可以同时提交：先按选项推进，再把补充要求带上
            reply = "用户选择了第 " + (optionIndex + 1) + " 项：" + options.get(optionIndex) + "。";
            if (hasText) reply += "补充说明：" + text.trim() + "。";
            reply += "请按此继续，不要重复提问。";
        } else if (hasText) {
            reply = "用户补充说明：" + text.trim() + "。请据此继续。";
        } else {
            return false;
        }

        p.row.setStatus("ANSWERED");
        p.row.setAnswerIndex(optionIndex);
        p.row.setAnswerText(text);
        p.row.setAnsweredAt(LocalDateTime.now());
        saveStatus(p.row);
        pending.remove(questionId);
        cancelTimeout(p);
        p.future.complete(new AskResult(reply, true));
        pushAnswered(p.row);
        log.info("任务 {} 的问题 {} 已由用户作答", taskId, questionId);
        return true;
    }

    /** 某任务的提问记录（含已答，用于页面恢复与审计） */
    public List<TaskQuestion> listByTask(Long taskId) {
        List<TaskQuestion> list = questionMapper.selectList(new LambdaQueryWrapper<TaskQuestion>()
                .eq(TaskQuestion::getTaskId, taskId)
                .orderByAsc(TaskQuestion::getId));
        list.forEach(q -> q.setOptions(parseOptions(q)));
        return list;
    }

    /** 会话下所有未决问题：进入对话页时一次拉取 */
    public List<TaskQuestion> pendingBySession(Long sessionId) {
        List<TaskQuestion> list = questionMapper.pendingBySession(sessionId);
        list.forEach(q -> q.setOptions(parseOptions(q)));
        return list;
    }

    /** 任务终态/取消：把该任务所有未决问题收尾，防止 future 泄漏 */
    public void cancelByTask(Long taskId, String reason) {
        List<Pending> hit = new ArrayList<>();
        for (Pending p : pending.values()) {
            if (p.row.getTaskId().equals(taskId)) hit.add(p);
        }
        for (Pending p : hit) {
            p.row.setStatus("CANCELLED");
            p.row.setAnsweredAt(LocalDateTime.now());
            saveStatus(p.row);
            pending.remove(p.row.getId());
            cancelTimeout(p);
            p.future.complete(new AskResult("任务已结束（" + reason + "），无需继续等待用户答复。", false));
        }
        // future 完成回调里会累加等待时长，所以清理放在最后
        waitedMs.remove(taskId);
    }

    /** 该任务累计等待用户作答的时长（毫秒） */
    public long waitedMillis(Long taskId) {
        AtomicLong v = waitedMs.get(taskId);
        return v == null ? 0L : v.get();
    }

    /** 超时：让模型按最佳判断继续，任务不失败 */
    private void expire(Long questionId) {
        Pending p = pending.remove(questionId);
        if (p == null) return;
        p.row.setStatus("EXPIRED");
        p.row.setAnsweredAt(LocalDateTime.now());
        saveStatus(p.row);
        p.future.complete(new AskResult("用户未在 " + props.getAsk().getTimeoutSec()
                + " 秒内响应。请按你判断的最优方案继续，并在最终结论中注明该假设。", false));
        pushAnswered(p.row);
        log.info("问题 {} 等待超时，已放行模型继续执行", questionId);
    }

    private void cancelTimeout(Pending p) {
        if (p.timeoutTask != null) p.timeoutTask.cancel(false);
    }

    private void saveStatus(TaskQuestion row) {
        try {
            questionMapper.update(null, new LambdaUpdateWrapper<TaskQuestion>()
                    .eq(TaskQuestion::getId, row.getId())
                    .set(TaskQuestion::getStatus, row.getStatus())
                    .set(TaskQuestion::getAnswerIndex, row.getAnswerIndex())
                    .set(TaskQuestion::getAnswerText, row.getAnswerText())
                    .set(TaskQuestion::getAnsweredAt, row.getAnsweredAt()));
        } catch (Exception e) {
            log.warn("更新问题状态失败 {}: {}", row.getId(), e.getMessage());
        }
    }

    private List<String> parseOptions(TaskQuestion row) {
        try {
            return objectMapper.readValue(row.getOptionsJson(),
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            return List.of();
        }
    }

    private void pushQuestion(TaskQuestion row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("taskId", row.getTaskId());
        m.put("question", row.getQuestion());
        m.put("options", parseOptions(row));
        m.put("recommended", row.getRecommended());
        m.put("agentName", row.getAgentName());
        m.put("askedAt", String.valueOf(row.getAskedAt()));
        try {
            sseService.pushQuestion(row.getTaskId(), objectMapper.writeValueAsString(m));
        } catch (Exception e) {
            log.debug("推送问题事件失败: {}", e.getMessage());
        }
    }

    private void pushAnswered(TaskQuestion row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("taskId", row.getTaskId());
        m.put("status", row.getStatus());
        m.put("answerIndex", row.getAnswerIndex());
        m.put("answerText", row.getAnswerText());
        try {
            sseService.pushQuestionAnswered(row.getTaskId(), objectMapper.writeValueAsString(m));
        } catch (Exception e) {
            log.debug("推送问题答复事件失败: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }
}
