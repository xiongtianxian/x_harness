package com.xharness.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.dto.TokenUsage;
import com.xharness.entity.Agent;
import com.xharness.entity.AiTask;
import com.xharness.entity.McpServer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Orca 执行器：调用 orca launch 把「提示词 + 模型 + MCP」下发给底层 Code Agent。
 * <p>
 * 职责边界（别混淆）：多智能体协作不在这里，而在 {@link com.xharness.scheduler.TaskDispatcher}
 * —— 由它决定谁上场、按什么顺序、把上一棒的产出传给下一棒。本类只回答「一个角色怎么真正动手」，
 * 一次调用 = 一个角色的一个阶段。
 * <p>
 * Orca 在本项目中承担两件事：<br>
 * 1) 启动器：用非交互模式（-p）拉起指定 Code Agent，并把该智能体的模型 Key 注入环境变量；<br>
 * 2) 配置分发：把 MCP 写进 Orca 配置、把 SKILL.md 落到 ~/.orca/skills，让底层 Agent 直接可用。<br>
 * 真正的推理与工具循环由 -a 指定的 Code Agent 完成（默认 orca，也可换成 codex / claude-code / qwen-code）。
 * <p>
 * harness.executor.mode=orca 时激活。
 */
@Slf4j
@Component("orcaAgentExecutor")
@ConditionalOnProperty(name = "harness.executor.mode", havingValue = "orca")
@RequiredArgsConstructor
public class OrcaAgentExecutor implements AgentExecutor {

    private final HarnessProperties props;
    private final com.xharness.service.QuestionService questionService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String execute(ExecutionContext ctx) throws Exception {
        AiTask task = ctx.getTask();
        Agent agent = ctx.getAgent();
        String workDir = ctx.getWorkDir();
        String orcaBin = orcaBin();

        if (agent == null) {
            throw new BizException("会话未绑定智能体，无法执行");
        }
        ctx.getLog().accept("INFO", "Orca 执行器启动: agent=" + agent.getName()
                + " model=" + ctx.getModelKey()
                + " mcp=" + (ctx.getMcpServers() == null ? 0 : ctx.getMcpServers().size()));

        // 1. 把智能体绑定的 MCP 同步进 Orca（项目级作用域）
        syncMcp(ctx, orcaBin, workDir);

        // 1.1 非交互模式（-p）下 Orca 无法弹终端确认，会把 MCP 工具当拒绝处理，
        //     所以执行前把平台 MCP 的工具加入权限放行列表，真正由平台弹窗让用户拍板 / 直接查库
        ensureMcpPermissions(ctx.getMcpServers());

        // 2. 组装命令：orca launch -p --output stream-json [-m provider/model] [-a agent] "prompt"
        //    用 stream-json 而不是纯文本：既保留逐条事件（可实时进日志），
        //    又能在最后的 result 事件里拿到真实 usage（inputTokens/outputTokens/costUsd）。
        List<String> cmd = new ArrayList<>();
        cmd.add(orcaBin);
        cmd.add("launch");
        cmd.add("-p");
        cmd.add("--output");
        cmd.add("stream-json");
        String modelKey = ctx.getModelKey();
        if (modelKey != null && !modelKey.isBlank()) {
            cmd.add("-m");
            cmd.add(modelKey);
        }
        String orcaAgent = props.getExecutor().getOrcaAgent();
        if (orcaAgent != null && !orcaAgent.isBlank()) {
            cmd.add("-a");
            cmd.add(orcaAgent);
        }
        cmd.add(ctx.fullPrompt());
        ctx.getLog().accept("DEBUG", "执行命令: " + orcaBin + " launch -p -m " + modelKey + " <prompt "
                + ctx.fullPrompt().length() + " 字符>");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(new File(workDir));
        pb.redirectErrorStream(true);
        // 注入该智能体所绑定模型的 API Key（每个 Agent 用自己的 Key）
        if (ctx.getModelEnv() != null && !ctx.getModelEnv().isEmpty()) {
            pb.environment().putAll(ctx.getModelEnv());
            ctx.getLog().accept("DEBUG", "已注入模型凭据环境变量: " + String.join(", ", ctx.getModelEnv().keySet()));
        }
        Process process;
        try {
            process = pb.start();
            // 非交互模式：立刻关闭 stdin，否则 orca 可能一直等待输入而挂住
            try {
                process.getOutputStream().close();
            } catch (Exception ignored) {
            }
        } catch (Exception e) {
            throw new BizException("无法启动 orca（" + orcaBin + "）: " + e.getMessage()
                    + "；请确认已安装 Orca 或配置 harness.executor.orca-bin");
        }

        // body = 模型「说了什么」（对话正文）；raw = 全部原始输出（排错用）；stats = 调用链统计
        StringBuilder body = new StringBuilder();
        StringBuilder raw = new StringBuilder();
        RunStats stats = new RunStats();
        LoopGuard guard = new LoopGuard(props.getLoop());
        Thread reader = new Thread(() -> stream(process.getInputStream(), ctx, body, raw, stats, guard),
                "orca-output-" + task.getId());
        reader.start();

        long timeoutSec = props.getExecutor().getTimeoutSec();
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        int exitCode = -1;
        boolean limited = false;
        String limitReason = null;
        try {
            while (true) {
                if (ctx.isCancelled()) {
                    ctx.getLog().accept("WARN", "收到取消信号，终止 orca 进程");
                    process.destroyForcibly();
                    throw new InterruptedException("任务已取消");
                }
                if (guard.hardStop()) {
                    // 循环控制触顶：终止子进程，用已产出的正文收敛收尾（不按失败处理）
                    limitReason = guard.limitReason();
                    limited = true;
                    ctx.getLog().accept("WARN", "触发循环控制上限（" + limitReason + "），终止子进程并收敛输出");
                    ctx.emitTrace("error", "已达执行循环上限（" + limitReason + "），本轮已收敛输出，未确认项可继续追问");
                    process.destroyForcibly();
                    break;
                }
                if (!process.isAlive()) {
                    exitCode = process.exitValue();
                    break;
                }
                if (System.currentTimeMillis() > deadline + questionService.waitedMillis(task.getId())) {
                    ctx.getLog().accept("ERROR", "执行超时(" + timeoutSec + "s，不含等待用户的时间)，终止 orca 进程");
                    process.destroyForcibly();
                    throw new BizException("Orca 执行超时");
                }
                Thread.sleep(200);
            }
            reader.join(3000);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            // 进程结束/被取消时，清理该任务残留的未决问题，避免 future 泄漏
            try {
                questionService.cancelByTask(task.getId(), "执行进程已结束");
            } catch (Exception ignored) {
            }
        }

        // 循环控制触顶：跳过「退出码非 0」报错分支，用已产出正文收尾并注明收敛原因
        if (limited) {
            try {
                reader.join(1500);
            } catch (InterruptedException ignored) {
            }
            if (stats.total > 0) ctx.getLog().accept("INFO", stats.summary());
            ctx.getLog().accept("INFO", loopSummary(guard));
            ctx.getLog().accept("WARN", "任务因循环控制收敛结束：" + limitReason);
            String partial = stripAnsi(body.toString()).trim();
            String note = "\n\n---\n⚠️ 本次执行触发了循环控制上限（" + limitReason
                    + "），已基于现有信息收敛输出；未确认的事项请继续追问，或把任务拆小后重试。";
            return (partial.isEmpty() ? "（模型尚未产出正文，已因循环控制提前收敛）" : partial) + note;
        }

        if (exitCode != 0) {
            String tail = raw.length() > 1200 ? raw.substring(raw.length() - 1200) : raw.toString();
            throw new BizException("orca 退出码 " + exitCode + ": " + redact(tail).trim());
        }
        TokenUsage usage = ctx.getUsage();
        if (usage != null && !usage.isEmpty()) {
            ctx.getLog().accept("INFO", "本次用量: 输入 " + usage.getInputTokens() + " / 输出 "
                    + usage.getOutputTokens() + " tokens" + (usage.getNumTurns() == null ? "" : "，"
                    + usage.getNumTurns() + " 轮推理"));
        } else {
            ctx.getLog().accept("WARN", "未从执行器拿到 token 用量，本次不计入统计");
        }
        // 过程摘要（持久化到执行日志，刷新后仍可回看做了什么）
        if (stats.total > 0) {
            ctx.getLog().accept("INFO", stats.summary());
        }
        if (guard.enabled()) {
            ctx.getLog().accept("INFO", loopSummary(guard));
        }
        ctx.getLog().accept("SUCCESS", "Orca 执行完成");
        // 对话正文只要模型「说了什么」：工具调用轨迹（⏺ Read/Write/Bash…）已进执行日志，
        // 这里剔除掉，避免消息里堆满 ⏺ Read(...) 而看不到结论。
        String text = stripAnsi(body.toString()).trim();
        if (text.isEmpty()) {
            // 兜底：没有结构化事件时（旧版 orca / 纯文本降级），从原始输出里挑非 JSON 行
            StringBuilder fallback = new StringBuilder();
            for (String line : raw.toString().split("\n")) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("{")) continue;
                if (!isToolTrace(s)) fallback.append(s).append('\n');
            }
            text = stripAnsi(fallback.toString()).trim();
        }
        if (text.length() > 6000) text = text.substring(text.length() - 6000);
        return text.isEmpty() ? "orca://task/" + task.getId() + "/commit/" + headCommit(workDir) : text;
    }

    /** 基础设施日志识别：MCP 桥接输出、node 堆栈、错误对象字段等，均不应展示给用户或写入日志 */
    private boolean isInfraNoise(String s) {
        String t = s.trim();
        if (t.matches("^\\[\\d+\\].*")) return true;                    // mcp-remote 的 [pid] 日志
        if (t.startsWith("at ")) return true;                           // JS 调用栈
        if (t.matches("^(code|data|stack|name|message|status|statusText|text|path):.*$")) return true;
        if (t.equals("{") || t.equals("}") || t.equals("},") || t.equals("],") || t.equals("]")) return true;
        if (t.contains("mcp-remote") || t.contains("SdkHttpError")
                || t.contains("CLIENT_HTTP_NOT_IMPLEMENTED") || t.contains("StreamableHTTPClientTransport")) return true;
        if (t.contains("token=eyJ") || t.contains("Bearer eyJ")) return true;
        return false;
    }

    /** 脱敏：错误摘要里不应出现令牌 */
    private String redact(String s) {
        if (s == null) return "";
        return s.replaceAll("(token=)[^&\\s\"']+", "$1***")
                .replaceAll("(Bearer )[A-Za-z0-9._-]+", "$1***");
    }

    /** 去掉 ANSI 颜色/光标控制序列，避免 SSE 日志与对话正文出现乱码 */
    private String stripAnsi(String s) {        if (s == null) return "";
        return s.replaceAll("\u001B\\[[0-9;?]*[a-zA-Z]", "")
                .replaceAll("\u001B\\][^\u0007]*\u0007", "")
                .replace("\r", "");
    }

    /** 把智能体绑定的 MCP 注册到 Orca（项目作用域），供本次执行使用 */
    private void syncMcp(ExecutionContext ctx, String orcaBin, String workDir) {
        List<McpServer> servers = ctx.getMcpServers();
        if (servers == null || servers.isEmpty()) {
            ctx.getLog().accept("INFO", "该智能体未绑定 MCP，跳过 MCP 注入");
            return;
        }
        for (McpServer s : servers) {
            List<String> cmd = new ArrayList<>();
            cmd.add(orcaBin);
            cmd.add("mcp");
            cmd.add("install");
            cmd.add(s.getName());
            cmd.add("--scope");
            cmd.add("project");
            if ("STDIO".equalsIgnoreCase(s.getType())) {
                cmd.add("--command");
                cmd.add(s.getCommand());
                List<String> args = parseArgs(s.getArgsJson());
                if (!args.isEmpty()) {
                    cmd.add("--args");
                    cmd.addAll(args);
                }
            } else {
                // SSE/HTTP：通过 mcp-remote 桥接
                cmd.add("--command");
                cmd.add("npx");
                cmd.add("--args");
                cmd.add("-y");
                cmd.add("mcp-remote");
                cmd.add(s.getUrl());
            }
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(new File(workDir));
                pb.redirectErrorStream(true);
                Process p = pb.start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                p.waitFor(30, TimeUnit.SECONDS);
                if (p.exitValue() == 0) {
                    ctx.getLog().accept("INFO", "MCP 已注入: " + s.getName());
                } else {
                    ctx.getLog().accept("WARN", "MCP 注入失败 " + s.getName() + ": " + out);
                }
            } catch (Exception e) {
                ctx.getLog().accept("WARN", "MCP 注入异常 " + s.getName() + ": " + e.getMessage());
            }
        }
    }

    /**
     * 把平台内置 MCP 的工具写入 Orca 权限放行列表。
     * 非交互模式（-p）没有终端可弹确认框，Orca 会直接拒绝所有未放行的 MCP 工具调用
     * （ask_user 被拒 → 只能文字提问；query/execute 被拒 → 查不了库）。
     * 平台自己已按项目隔离并审计这些工具，这里统一放行。
     */
    private synchronized void ensureMcpPermissions(List<McpServer> servers) {
        if (servers == null || servers.isEmpty()) return;
        java.nio.file.Path file = java.nio.file.Path.of(System.getProperty("user.home"), ".orca", "settings.json");
        try {
            ObjectNode root = java.nio.file.Files.exists(file)
                    ? (ObjectNode) objectMapper.readTree(java.nio.file.Files.readString(file))
                    : objectMapper.createObjectNode();
            ObjectNode perms = root.with("agents").with("orca").with("permissions");
            ArrayNode allow = perms.path("allow").isArray()
                    ? (ArrayNode) perms.path("allow") : objectMapper.createArrayNode();
            boolean changed = false;
            for (McpServer s : servers) {
                // 只放行平台内置 MCP（URL 指向 /api/mcp/），第三方 MCP 仍走 Orca 自己的策略
                String url = s.getUrl() == null ? "" : s.getUrl();
                if (!url.contains("/api/mcp/") || s.getName() == null || s.getName().isBlank()) continue;
                for (String tool : List.of("ask_user", "query", "execute", "list_tables",
                        "search_memory", "search_docs", "repo_map", "get_schema")) {
                    String name = "mcp__" + s.getName() + "__" + tool;
                    boolean exists = false;
                    for (JsonNode n : allow) {
                        if (name.equals(n.asText())) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        allow.add(name);
                        changed = true;
                    }
                }
            }
            if (!changed) return;
            perms.set("allow", allow);
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(root));
            log.info("已放行平台 MCP 工具（ask_user/query/execute/list_tables）到 Orca 权限列表");
        } catch (Exception e) {
            log.warn("写入 Orca 权限放行失败: {}", e.getMessage());
        }
    }

    private List<String> parseArgs(String json) {
        List<String> list = new ArrayList<>();
        if (json == null || json.isBlank()) return list;
        // 轻量解析：支持 ["a","b"] 形式，避免为一行配置引入额外依赖
        String s = json.trim();
        if (s.startsWith("[")) s = s.substring(1);
        if (s.endsWith("]")) s = s.substring(0, s.length() - 1);
        for (String part : s.split(",")) {
            String v = part.trim();
            if (v.startsWith("\"")) v = v.substring(1);
            if (v.endsWith("\"")) v = v.substring(0, v.length() - 1);
            if (!v.isEmpty()) list.add(v);
        }
        return list;
    }

    private String orcaBin() {
        String bin = props.getExecutor().getOrcaBin();
        return (bin == null || bin.isBlank()) ? "orca" : bin;
    }

    /**
     * 读取 stream-json 事件流。
     * <p>
     * 每行是一个 JSON 事件（init / text / result / 工具事件…）。能解析的走事件分派，
     * 解析不了的行（旧版 orca 的纯文本、orcar 自身的错误提示）退回文本通道，
     * 保证换实现或版本回退时任务不会因为「格式不认识」直接失败。
     */
    private void stream(InputStream is, ExecutionContext ctx, StringBuilder body, StringBuilder raw, RunStats stats,
                        LoopGuard guard) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String clean = stripAnsi(line).trim();
                if (clean.isEmpty()) continue;
                // MCP 桥接（mcp-remote）与 node 堆栈等基础设施日志：不进对话正文、不进执行日志（可能含令牌）
                if (isInfraNoise(clean)) {
                    raw.append(clean).append('\n');
                    continue;
                }
                raw.append(clean).append('\n');
                if (clean.startsWith("{") && handleEvent(clean, ctx, body, stats, guard)) continue;
                boolean toolTrace = isToolTrace(clean);
                if (!toolTrace) body.append(clean).append('\n');
                ctx.getLog().accept(toolTrace ? "DEBUG" : "INFO", clean);
                // 同步推送到聊天窗口的执行过程（实时）
                ctx.emitTrace(toolTrace ? "tool" : "text",
                        clean.replaceAll("^[⏺•]\\s*", ""));
            }
        } catch (Exception ignored) {
        }
    }

    /** 解析一条事件；返回 true 表示已消费 */
    private boolean handleEvent(String json, ExecutionContext ctx, StringBuilder body, RunStats stats, LoopGuard guard) {
        try {
            JsonNode n = objectMapper.readTree(json);
            String type = n.path("type").asText("");
            TokenUsage usage = ctx.getUsage();
            switch (type) {
                case "init" -> {
                    if (usage != null) usage.setSessionId(n.path("sessionId").asText(null));
                    JsonNode tools = n.path("tools");
                    ctx.getLog().accept("DEBUG", "底层 Agent 会话 " + n.path("sessionId").asText("-")
                            + " · 模型 " + n.path("model").asText("-")
                            + (tools.isArray() ? " · 工具 " + tools.size() + " 个" : ""));
                    ctx.emitTrace("info", "底层 Agent 已启动 · 模型 " + n.path("model").asText("-")
                            + (tools.isArray() ? " · 可用工具 " + tools.size() + " 个" : ""));
                    return true;
                }
                case "text" -> {
                    String t = n.path("text").asText("");
                    if (!t.isEmpty()) {
                        body.append(t);
                        ctx.emitTrace("text", t);
                    }
                    return true;
                }
                case "result" -> {
                    if (usage != null) {
                        JsonNode u = n.path("usage");
                        if (u.has("inputTokens")) usage.setInputTokens(u.path("inputTokens").asInt());
                        if (u.has("outputTokens")) usage.setOutputTokens(u.path("outputTokens").asInt());
                        if (n.has("numTurns")) usage.setNumTurns(n.path("numTurns").asInt());
                        if (n.has("costUsd")) usage.setCostUsd(n.path("costUsd").asDouble());
                        String sid = n.path("sessionId").asText(null);
                        if (sid != null && !sid.isBlank()) usage.setSessionId(sid);
                    }
                    if (body.length() == 0) {
                        String t = n.path("result").asText("");
                        if (!t.isEmpty()) body.append(t);
                    }
                    if (n.has("ok") && !n.path("ok").asBoolean(true)) {
                        ctx.getLog().accept("WARN", "底层 Agent 报告失败: "
                                + n.path("error").asText(n.path("message").asText("未知原因")));
                        ctx.emitTrace("error", "底层 Agent 报告失败: "
                                + n.path("error").asText(n.path("message").asText("未知原因")));
                    } else {
                        ctx.emitTrace("info", "本轮推理结束");
                    }
                    return true;
                }
                default -> {
                    // 循环控制：记录模型回合数（assistant 消息，按 message id 去重）
                    if (isAssistantTurn(n)) {
                        String turnKey = n.path("message").path("id").asText(n.path("id").asText(""));
                        for (String msg : guard.onTurn(turnKey)) {
                            ctx.getLog().accept("WARN", msg);
                            ctx.emitTrace("error", msg);
                        }
                    }
                    // 思考过程单独一类，前端灰显、可折叠；同一条消息里可能同时带思考与工具调用
                    String think = extractThinking(n);
                    if (think != null && !think.isBlank()) {
                        ctx.getLog().accept("DEBUG", "[思考] " + truncate(think.replace('\n', ' '), 300));
                        ctx.emitTrace("think", truncate(think, 2000));
                    }
                    // 工具调用/结果：归类为 读取/搜索/编辑/创建/命令/MCP，推送可展开的调用链
                    ToolTrace tool = extractTool(n);
                    if (tool != null) {
                        stats.record(tool);
                        // 循环控制：预算 + 重复/停滞检测（只统计调用事件，不含结果）
                        if (!tool.isResult) {
                            for (String msg : guard.onToolCall(tool.kind, tool.name, tool.detail)) {
                                ctx.getLog().accept("WARN", msg);
                                ctx.emitTrace("error", msg);
                            }
                        }
                        // 相同结果只展示一次（例如「搜索不完整：已达预算」会在多轮检索里重复出现）
                        if (stats.firstResult(tool)) {
                            ctx.getLog().accept("DEBUG", tool.title + (tool.detail.isEmpty()
                                    ? "" : " | " + truncate(tool.detail.replace('\n', ' '), 300)));
                            emitToolTrace(ctx, tool.kind, tool.title, tool.detail);
                        }
                    } else if (think == null) {
                        String summary = summarizeEvent(n);
                        if (!summary.isEmpty()) {
                            ctx.getLog().accept("DEBUG", summary);
                            ctx.emitTrace("tool", summary);
                        }
                    }
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** 是否是模型回合事件（assistant 消息，内容含 text 或 tool_use 才算一个回合） */
    private boolean isAssistantTurn(JsonNode n) {
        String type = n.path("type").asText("");
        boolean assistant = type.contains("assistant")
                || ("message".equals(type) && "assistant".equals(n.path("message").path("role").asText("")));
        if (!assistant) return false;
        JsonNode content = n.path("message").path("content");
        if (content.isArray()) {
            for (JsonNode it : content) {
                String t = it.path("type").asText("");
                if ("tool_use".equals(t) || "text".equals(t)) return true;
            }
            return false;
        }
        return true;
    }

    private String loopSummary(LoopGuard g) {
        HarnessProperties.Loop c = props.getLoop();
        return "循环控制: 回合 " + g.turns() + "/" + c.getMaxTurns()
                + "，工具调用 " + g.total() + "/" + c.getMaxToolCalls()
                + "，搜索 " + g.search() + "/" + c.getMaxSearchCalls()
                + "，读取 " + g.read() + "/" + c.getMaxReadCalls();
    }

    /** 把非正文事件压成一行日志 */
    private String summarizeEvent(JsonNode n) {
        String type = n.path("type").asText("");
        if (type.isEmpty()) return "";
        if (type.contains("tool")) {
            String name = n.path("name").asText(n.path("tool").asText(""));
            if (name.isEmpty()) return "工具事件: " + type;
            String hint = n.path("input").path("file_path").asText(
                    n.path("input").path("command").asText(""));
            return "工具 " + name + (hint.isEmpty() ? "" : " · " + truncate(hint, 60));
        }
        return "";
    }

    /** 一条工具调用/结果的可展示信息：动作类型 + 一行标题 + 详情（完整入参或返回） */
    private static class ToolTrace {
        String kind = "tool";
        String name = "";
        String title = "";
        String detail = "";
        JsonNode input;
        boolean isResult;
    }

    /** 一次执行的过程统计：动作次数 + 改动文件，执行结束后写入日志（持久化） */
    private static class RunStats {
        volatile int total;
        final Map<String, Integer> byAction = new java.util.concurrent.ConcurrentHashMap<>();
        final Set<String> edited = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final Set<String> created = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** 已展示过的工具结果：同一条结果（如「搜索不完整」提示）反复出现时只展示一次，避免刷屏 */
        final Set<String> shownResults = java.util.concurrent.ConcurrentHashMap.newKeySet();

        /** 结果是否首次出现；调用类事件不参与去重 */
        boolean firstResult(ToolTrace t) {
            if (t == null) return false;
            if (!t.isResult) return true;
            String key = t.kind + '\u0001' + t.title + '\u0001' + t.detail;
            return shownResults.add(key);
        }

        void record(ToolTrace t) {
            if (t == null || t.isResult) return;
            total++;
            byAction.merge(t.kind, 1, Integer::sum);
            String file = t.input == null ? "" : t.input.path("file_path").asText(t.input.path("path").asText(""));
            if (file.isBlank()) return;
            if ("edit".equals(t.kind)) edited.add(file);
            else if ("create".equals(t.kind)) created.add(file);
        }

        String summary() {
            StringBuilder sb = new StringBuilder("本次调用 ").append(total).append(" 次工具");
            if (!byAction.isEmpty()) {
                sb.append("：").append(byAction.entrySet().stream()
                        .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                        .map(e -> labelOf(e.getKey()) + " " + e.getValue())
                        .collect(java.util.stream.Collectors.joining("、")));
            }
            Set<String> changed = new LinkedHashSet<>(created);
            changed.addAll(edited);
            if (!changed.isEmpty()) {
                List<String> list = new ArrayList<>(changed);
                String preview = list.size() <= 8 ? String.join(", ", list)
                        : String.join(", ", list.subList(0, 8)) + " 等 " + list.size() + " 个";
                sb.append("；改动文件 ").append(list.size()).append(" 个：").append(preview);
            }
            return sb.toString();
        }

        private static String labelOf(String kind) {
            return switch (kind) {
                case "read" -> "读取";
                case "search" -> "搜索";
                case "edit" -> "编辑";
                case "create" -> "创建/写入";
                case "run" -> "命令";
                case "mcp" -> "MCP";
                default -> "工具";
            };
        }
    }

    /**
     * 从事件里提取工具信息。兼容两种常见结构：
     * 扁平事件 {"type":"tool_use","name":"LS","input":{...}}，
     * 嵌套消息 {"type":"assistant","message":{"content":[{"type":"tool_use",...}]}}。
     */
    private ToolTrace extractTool(JsonNode n) {
        JsonNode content = n.path("message").path("content");
        if (content.isArray()) {
            for (JsonNode item : content) {
                ToolTrace t = toolTraceOf(item);
                if (t != null) return t;
            }
        }
        return toolTraceOf(n);
    }

    private ToolTrace toolTraceOf(JsonNode n) {
        String type = n.path("type").asText("");
        if (type.isEmpty()) return null;
        String name = n.path("name").asText(n.path("tool").asText(n.path("tool_name").asText("")));
        boolean isResult = type.contains("tool_result") || n.has("tool_use_id") || n.has("tool_call_id");
        boolean isCall = type.contains("tool_use") || (!isResult && (n.has("input") || n.has("arguments")));
        if (!isResult && !isCall) return null;

        ToolTrace t = new ToolTrace();
        t.name = name;
        t.isResult = isResult;
        if (isResult) {
            t.kind = "result";
            t.title = name.isBlank() ? "工具结果" : "结果 · " + name;
            String text = contentText(n.has("content") ? n.path("content") : n.path("result"));
            t.detail = truncate(text.isBlank() ? pretty(n) : text, 4000);
            return t;
        }
        JsonNode input = n.has("input") ? n.path("input") : n.path("arguments");
        t.input = input;
        t.kind = actionOf(name, input);
        t.title = toolTitle(t.kind, name, input);
        t.detail = input.isMissingNode() || input.isNull() ? "" : truncate(pretty(input), 4000);
        return t;
    }

    /** 工具名 → 展示动作：read / search / edit / create / run / mcp / tool */
    private String actionOf(String name, JsonNode input) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        // 平台内置 MCP 工具优先识别（mysql query/execute、ask_user）
        if (n.startsWith("mcp__") || n.contains("__")
                || n.equals("ask_user") || n.equals("query")
                || n.equals("execute") || n.equals("list_tables")) return "mcp";
        if (n.equals("read") || n.equals("ls") || n.contains("read") || n.contains("cat")) return "read";
        if (n.equals("grep") || n.equals("glob") || n.contains("search") || n.contains("find")) return "search";
        if (n.contains("edit") || n.contains("patch")) return "edit";
        if (n.contains("write") || n.contains("create")) return "create";
        if (n.contains("bash") || n.contains("shell") || n.contains("terminal") || n.equals("exec")) return "run";
        return "tool";
    }

    /** 生成 Trae 风格的一行标题：动词 + 对象 */
    private String toolTitle(String action, String name, JsonNode input) {
        String target = switch (action) {
            case "read" -> hint(input, "file_path", "path", "directory", "pattern");
            case "search" -> hint(input, "pattern", "query", "glob", "path");
            case "edit", "create" -> hint(input, "file_path", "path");
            case "run" -> truncate(hint(input, "command"), 80);
            case "mcp" -> name;
            default -> hint(input, "file_path", "path", "command", "pattern", "query", "description");
        };
        if (target == null || target.isBlank()) target = name;
        return switch (action) {
            case "read" -> "读取 " + target;
            case "search" -> "搜索 " + target;
            case "edit" -> "编辑 " + target;
            case "create" -> "创建/写入 " + target;
            case "run" -> "执行命令 " + target;
            case "mcp" -> "调用 MCP 工具 " + target;
            default -> "工具 " + name + (target.equals(name) ? "" : " · " + target);
        };
    }

    /** 按候选字段顺序取第一个非空值作为摘要 */
    private String hint(JsonNode input, String... fields) {
        if (input == null || input.isMissingNode() || !input.isObject()) return "";
        for (String f : fields) {
            String v = input.path(f).asText("");
            if (!v.isBlank()) return truncate(v.replace('\n', ' '), 80);
        }
        return "";
    }

    /** 从事件里提取思考内容（thinking / reasoning，含 assistant.message.content 里的块） */
    private String extractThinking(JsonNode n) {
        String type = n.path("type").asText("");
        if (type.contains("thinking") || type.contains("reasoning")) {
            String t = contentText(n.has("thinking") ? n.path("thinking")
                    : (n.has("text") ? n.path("text") : n.path("content")));
            if (!t.isBlank()) return t;
        }
        JsonNode content = n.path("message").path("content");
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : content) {
                String it = item.path("type").asText("");
                if (it.contains("thinking") || it.contains("reasoning")) {
                    String t = contentText(item.has("thinking") ? item.path("thinking") : item.path("text"));
                    if (!t.isBlank()) sb.append(t).append('\n');
                }
            }
            return sb.length() == 0 ? null : sb.toString().trim();
        }
        return null;
    }

    /** 把 content 字段（字符串 / [{type:text,text}] / 对象）压成纯文本 */
    private String contentText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        if (node.isTextual()) return node.asText();
        if (node.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : node) {
                String s = item.isTextual() ? item.asText()
                        : item.path("text").asText(item.path("content").asText(""));
                if (!s.isBlank()) sb.append(s).append('\n');
            }
            return sb.toString().trim();
        }
        if (node.isObject()) {
            String s = node.path("text").asText(node.path("content").asText(""));
            return s.isBlank() ? pretty(node) : s;
        }
        return node.asText("");
    }

    private String pretty(JsonNode node) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (Exception e) {
            return node.toString();
        }
    }

    /** 工具调用推送：动作类型 + 标题 + 完整详情（JSON），前端可展开查看 */
    private void emitToolTrace(ExecutionContext ctx, String kind, String title, String detail) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", title);
        if (detail != null && !detail.isBlank()) payload.put("detail", detail);
        try {
            ctx.emitTrace(kind, objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            ctx.emitTrace(kind, title);
        }
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /**
     * Orca 的终端输出里，工具调用形如「⏺ Read(xxx)」「⏺ Bash(...)」，以及权限/报错提示行。
     * 这些属于执行轨迹，只进日志，不算模型正文。
     */
    private boolean isToolTrace(String line) {
        String s = line == null ? "" : line.trim();
        if (s.isEmpty()) return true;
        if (s.startsWith("⏺") || s.startsWith("•")) return true;
        if (s.startsWith("✗") || s.startsWith("⚠")) return true;
        return s.matches("^\\s*(Write|Read|Edit|MultiEdit|Bash|Glob|Grep|LS|Task|TodoWrite|WebFetch)\\(.*\\)\\s*$");
    }

    private String headCommit(String workDir) {
        try {
            ProcessBuilder pb = new ProcessBuilder("git", "rev-parse", "--short", "HEAD");
            pb.directory(new File(workDir));
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            p.waitFor(5, TimeUnit.SECONDS);
            return out;
        } catch (Exception e) {
            return "unknown";
        }
    }
}
