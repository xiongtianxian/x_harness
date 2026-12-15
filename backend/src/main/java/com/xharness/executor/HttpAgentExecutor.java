package com.xharness.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.Agent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;

/**
 * HTTP 执行器：对接 Orca Remote Server 或任意兼容的 Agent HTTP 服务。
 * 请求体：{prompt, workdir, model, sessionId, stream:false, mcp:{...}}
 * 响应体：{output, resultRef, error}
 * harness.executor.mode=http 时激活。
 */
@Slf4j
@Component("httpAgentExecutor")
@ConditionalOnProperty(name = "harness.executor.mode", havingValue = "http")
@RequiredArgsConstructor
public class HttpAgentExecutor implements AgentExecutor {

    private final HarnessProperties props;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate = new RestTemplate();

    @Override
    public String execute(ExecutionContext ctx) throws Exception {
        HarnessProperties.Executor cfg = props.getExecutor();
        Agent agent = ctx.getAgent();
        String url = cfg.getHttpUrl().replaceAll("/$", "") + cfg.getHttpPath();
        ctx.getLog().accept("INFO", "HTTP 执行器请求: " + url);

        Map<String, Object> body = new HashMap<>();
        body.put("prompt", ctx.fullPrompt());
        body.put("workdir", ctx.getWorkDir());
        body.put("taskId", ctx.getTask().getId());
        body.put("model", ctx.getModelKey() != null ? ctx.getModelKey() : (agent == null ? null : agent.getModel()));
        body.put("systemPrompt", ctx.getSystemPrompt());
        body.put("builtinTools", ctx.getBuiltinTools());
        body.put("sessionId", "harness-task-" + ctx.getTask().getId());
        body.put("stream", false);
        if (ctx.getMcpServers() != null && !ctx.getMcpServers().isEmpty()) {
            body.put("mcpServers", ctx.getMcpServers());
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (cfg.getHttpToken() != null && !cfg.getHttpToken().isBlank()) {
            headers.setBearerAuth(cfg.getHttpToken());
        }
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        ResponseEntity<String> resp;
        try {
            resp = restTemplate.exchange(url, HttpMethod.POST, entity, String.class);
        } catch (Exception e) {
            ctx.getLog().accept("ERROR", "HTTP Agent 请求失败: " + e.getMessage());
            throw new BizException("HTTP Agent 请求失败: " + e.getMessage());
        }
        if (ctx.isCancelled()) throw new InterruptedException("任务已取消");
        if (!resp.getStatusCode().is2xxSuccessful()) {
            throw new BizException("HTTP Agent 返回 " + resp.getStatusCode() + ": " + resp.getBody());
        }

        Map<String, Object> result;
        try {
            result = objectMapper.readValue(resp.getBody(), Map.class);
        } catch (Exception e) {
            // 非 JSON 响应，直接当文本结果
            ctx.getLog().accept("INFO", "Agent 响应: " + truncate(resp.getBody()));
            return "http://task/" + ctx.getTask().getId();
        }
        if (result.get("error") != null) {
            throw new BizException("HTTP Agent 报错: " + result.get("error"));
        }
        if (result.get("output") != null) {
            ctx.getLog().accept("INFO", String.valueOf(result.get("output")));
        }
        Object ref = result.get("resultRef");
        return ref != null ? String.valueOf(ref) : "http://task/" + ctx.getTask().getId();
    }

    private String truncate(String s) {
        if (s == null) return "";
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }
}
