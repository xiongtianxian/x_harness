package com.xharness.monitor;

import com.xharness.entity.TaskLog;
import com.xharness.mapper.TaskLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * SSE 事件总线：任务日志与状态变更实时推送给前端监控面板。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SseService {

    private final TaskLogMapper taskLogMapper;
    private final Map<Long, SseEmitter> taskEmitters = new ConcurrentHashMap<>();
    private final Map<String, SseEmitter> monitorEmitters = new ConcurrentHashMap<>();

    public SseEmitter subscribeTask(Long taskId) {
        SseEmitter emitter = new SseEmitter(0L);
        taskEmitters.put(taskId, emitter);
        emitter.onCompletion(() -> taskEmitters.remove(taskId));
        emitter.onTimeout(() -> taskEmitters.remove(taskId));
        emitter.onError(e -> taskEmitters.remove(taskId));
        try {
            emitter.send(SseEmitter.event().name("connected").data("task-" + taskId));
        } catch (IOException ignored) {
        }
        return emitter;
    }

    public SseEmitter subscribeMonitor(String clientId) {
        SseEmitter emitter = new SseEmitter(0L);
        monitorEmitters.put(clientId, emitter);
        emitter.onCompletion(() -> monitorEmitters.remove(clientId));
        emitter.onTimeout(() -> monitorEmitters.remove(clientId));
        emitter.onError(e -> monitorEmitters.remove(clientId));
        try {
            emitter.send(SseEmitter.event().name("connected").data(clientId));
        } catch (IOException ignored) {
        }
        return emitter;
    }

    /** 任务日志：持久化 + 推送 */
    public void pushLog(Long taskId, String level, String message) {
        TaskLog tl = new TaskLog();
        tl.setTaskId(taskId);
        tl.setLevel(level);
        tl.setContent(message);
        try {
            taskLogMapper.insert(tl);
        } catch (Exception e) {
            log.warn("持久化任务日志失败: {}", e.getMessage());
        }
        broadcast(taskEmitters.get(taskId), "log", level + "|" + message, taskId);
    }

    /**
     * 执行过程事件（模型思考/输出片段、工具调用轨迹）：只实时推送，不落库。
     * 用于聊天窗口像主流 AI 一样实时展示「正在想什么、调用了什么」。
     * 数据格式：kind|text（kind: text / tool / info / error）
     */
    public void pushTrace(Long taskId, String kind, String text) {
        if (text == null || text.isBlank()) return;
        String clean = text.replace("\r", "");
        broadcast(taskEmitters.get(taskId), "trace", (kind == null ? "info" : kind) + "|" + clean, taskId);
    }

    /** 未决问题：Agent 中途提问，推给该任务的对话页 */
    public void pushQuestion(Long taskId, String json) {
        broadcast(taskEmitters.get(taskId), "question", json, taskId);
    }

    /** 问题已收尾（作答/超时/取消） */
    public void pushQuestionAnswered(Long taskId, String json) {
        broadcast(taskEmitters.get(taskId), "question_answered", json, taskId);
    }

    /** 任务状态变更：推送给监控面板与任务订阅者 */
    public void pushStatus(Long taskId, Long projectId, String status) {        String data = taskId + "|" + projectId + "|" + status;
        broadcast(taskEmitters.get(taskId), "status", data, taskId);
        monitorEmitters.forEach((id, emitter) -> broadcast(emitter, "status", data, taskId));
        if ("DONE".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status)) {
            SseEmitter e = taskEmitters.remove(taskId);
            if (e != null) e.complete();
        }
    }

    private void broadcast(SseEmitter emitter, String event, String data, Object tag) {
        if (emitter == null) return;
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 推送失败({}): {}", tag, e.getMessage());
        }
    }
}
