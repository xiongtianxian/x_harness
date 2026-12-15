package com.xharness.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.entity.AiTask;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.security.AccessService;
import com.xharness.service.ProjectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置 MySQL MCP Server。
 * <p>
 * 同时支持两种传输，兼容不同客户端：
 * <ul>
 *   <li>Streamable HTTP：直接 POST JSON-RPC 到 /mcp/{projectId}/sse（mcp-remote、新版客户端）</li>
 *   <li>旧版 HTTP+SSE：GET /mcp/{projectId}/sse 拿 endpoint，再 POST /mcp/{projectId}/messages</li>
 * </ul>
 * 按 projectId 隔离数据库配置，支持读写，所有 SQL 走审计。
 */
@Slf4j
@RestController
@RequestMapping("/mcp/{projectId}")
@RequiredArgsConstructor
public class McpController {

    private final McpServerService mcpService;
    private final ProjectService projectService;
    private final AccessService access;
    private final AiTaskMapper taskMapper;
    private final ObjectMapper objectMapper;

    /* ---------------- Streamable HTTP ---------------- */

    /** JSON-RPC 主入口：单条或批量请求。ask_user 走异步（DeferredResult），其余立即返回 */
    @PostMapping(value = {"/sse", "/messages", ""}, consumes = MediaType.APPLICATION_JSON_VALUE)
    public org.springframework.web.context.request.async.DeferredResult<ResponseEntity<?>> rpc(
            @PathVariable Long projectId,
            @RequestBody(required = false) JsonNode body,
            @RequestParam(required = false) Long taskId,
            @RequestParam(required = false) Long actorId) {
        var out = new org.springframework.web.context.request.async.DeferredResult<ResponseEntity<?>>();
        if (body == null || body.isNull()) {
            out.setResult(ResponseEntity.badRequest().build());
            return out;
        }
        // 鉴权：MCP 调用必须携带有效 token，且调用人能访问该项目；执行人一律以 token 为准，不信任入参
        access.requireProject(projectId);
        Long actor = resolveActor(projectId, taskId);
        if (body.isArray()) {
            List<Object> batch = new ArrayList<>();
            for (JsonNode node : body) {
                Object r = handleOne(projectId, node, taskId, actor);
                if (r == null) continue;
                if (r instanceof java.util.concurrent.CompletableFuture<?>) {
                    // 批量请求里不支持需要挂起的工具，直接给出错误信封
                    batch.add(errorEnvelope(node.get("id"), -32603, "ask_user 不支持批量调用，请单条请求"));
                    continue;
                }
                batch.add(r);
            }
            out.setResult(batch.isEmpty() ? ResponseEntity.accepted().build() : ResponseEntity.ok(batch));
            return out;
        }
        Object resp = handleOne(projectId, body, taskId, actor);
        if (resp == null) {
            out.setResult(ResponseEntity.accepted().build());
            return out;
        }
        if (resp instanceof java.util.concurrent.CompletableFuture<?> future) {
            future.whenComplete((v, ex) -> {
                if (v != null) {
                    out.setResult(ResponseEntity.ok(v));
                } else {
                    out.setResult(ResponseEntity.ok(errorEnvelope(body.get("id"), -32603,
                            ex == null ? "未知错误" : String.valueOf(ex.getMessage()))));
                }
            });
            return out;
        }
        out.setResult(ResponseEntity.ok(resp));
        return out;
    }

    private Map<String, Object> errorEnvelope(JsonNode idNode, int code, String message) {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("jsonrpc", "2.0");
        env.put("id", idNode == null || idNode.isNull()
                ? null : objectMapper.convertValue(idNode, Object.class));
        env.put("error", Map.of("code", code, "message", message == null ? "未知错误" : message));
        return env;
    }

    /** 旧版 SSE 通道：下发消息端点（带上鉴权 token 与任务归属，供后续 POST 使用） */
    @GetMapping(value = "/sse", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sse(@PathVariable Long projectId,
                          @RequestParam(required = false) String token,
                          @RequestParam(required = false) Long taskId,
                          @RequestParam(required = false) Long actorId) {
        access.requireProject(projectId);
        Long actor = resolveActor(projectId, taskId);
        SseEmitter emitter = new SseEmitter(0L);
        StringBuilder endpoint = new StringBuilder("/api/mcp/").append(projectId)
                .append("/messages?sessionId=").append(System.nanoTime());
        if (token != null && !token.isBlank()) {
            endpoint.append("&token=").append(java.net.URLEncoder.encode(token, java.nio.charset.StandardCharsets.UTF_8));
        }
        if (taskId != null) endpoint.append("&taskId=").append(taskId);
        if (actor != null) endpoint.append("&actorId=").append(actor);
        try {
            emitter.send(SseEmitter.event().name("endpoint").data(endpoint.toString()));
        } catch (IOException e) {
            log.warn("MCP SSE 下发 endpoint 失败: {}", e.getMessage());
        }
        return emitter;
    }

    /** 任务必须属于该项目，防止借他人 taskId 伪造审计归属 */
    private Long resolveActor(Long projectId, Long taskId) {
        Long actor = access.currentPersonId();
        if (taskId != null) {
            AiTask t = taskMapper.selectById(taskId);
            if (t == null || !projectId.equals(t.getProjectId())) {
                throw new BizException(403, "taskId 与项目不匹配");
            }
        }
        return actor;
    }

    private Object handleOne(Long projectId, JsonNode req, Long taskId, Long actorId) {
        String method = req.path("method").asText("");
        JsonNode idNode = req.get("id");

        // 通知类消息无 id，按规范返回 202 且无响应体
        if (idNode == null || idNode.isNull()) {
            return null;
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", objectMapper.convertValue(idNode, Object.class));

        try {
            switch (method) {
                case "initialize" -> resp.put("result", initialize());
                case "ping" -> resp.put("result", new LinkedHashMap<>());
                case "tools/list" -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("tools", mcpService.tools(projectId));
                    resp.put("result", result);
                }
                case "tools/call" -> {
                    Object result = callTool(projectId, taskId, actorId, req.path("params"));
                    if (result instanceof java.util.concurrent.CompletableFuture<?> future) {
                        // ask_user：挂起等待用户作答，异步完成后组装 JSON-RPC 响应
                        Object idValue = objectMapper.convertValue(idNode, Object.class);
                        return future.handle((value, ex) -> {
                            if (ex != null) {
                                return errorEnvelope(idNode, -32603, String.valueOf(ex.getMessage()));
                            }
                            Map<String, Object> env = new LinkedHashMap<>();
                            env.put("jsonrpc", "2.0");
                            env.put("id", idValue);
                            env.put("result", value);
                            return env;
                        });
                    }
                    resp.put("result", result);
                }
                default -> {
                    resp.put("error", Map.of("code", -32601, "message", "不支持的方法: " + method));
                }
            }
        } catch (Exception e) {
            log.warn("MCP 处理失败 {}: {}", method, e.getMessage());
            resp.put("error", Map.of("code", -32603, "message", String.valueOf(e.getMessage())));
        }
        return resp;
    }

    private Map<String, Object> initialize() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("protocolVersion", "2024-11-05");
        m.put("capabilities", Map.of("tools", Map.of()));
        m.put("serverInfo", Map.of("name", "x-harness-mysql-mcp", "version", "0.2.0"));
        return m;
    }

    private Object callTool(Long projectId, Long taskId, Long actorId, JsonNode params) {
        if (params == null || params.isMissingNode()) {
            throw new IllegalArgumentException("缺少 params");
        }
        String name = params.path("name").asText("");
        @SuppressWarnings("unchecked")
        Map<String, Object> args = params.path("arguments").isObject()
                ? objectMapper.convertValue(params.path("arguments"), Map.class)
                : Map.of();

        Object result = mcpService.callTool(projectId, taskId, actorId, name, args);
        if (result instanceof java.util.concurrent.CompletableFuture<?> future) {
            return future.thenApply(this::toolResult);
        }
        return toolResult(result);
    }

    /** 把工具返回值包装成 MCP 的 content 结构 */
    private Map<String, Object> toolResult(Object result) {
        String text = result == null ? "" : String.valueOf(result);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("content", List.of(Map.of("type", "text", "text", text)));
        out.put("isError", false);
        return out;
    }

    /* ---------------- 调试辅助 ---------------- */

    /** 供"测试连接"使用：确认该项目的业务库配置可用 */
    @GetMapping("/health")
    public ResponseEntity<?> health(@PathVariable Long projectId) {
        try {
            access.requireProject(projectId);
            Map<String, Object> r = projectService.testDbConnection(projectId);
            return ResponseEntity.ok(r);
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("ok", false, "message", String.valueOf(e.getMessage())));
        }
    }
}
