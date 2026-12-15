package com.xharness.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.Agent;
import com.xharness.entity.AiTask;
import com.xharness.mapper.AgentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本机 Agent CLI 执行器：通过 ProcessBuilder 调用 agent.cli 指定命令，
 * 支持 prompt 模板 / stdin / 文件三种传参方式，实时流式回传日志，支持超时与取消。
 * harness.executor.mode=cli 时激活。
 */
@Slf4j
@Component("cliAgentExecutor")
@ConditionalOnProperty(name = "harness.executor.mode", havingValue = "cli")
@RequiredArgsConstructor
public class CliAgentExecutor implements AgentExecutor {

    private final HarnessProperties props;
    private final AgentMapper agentMapper;
    private final ObjectMapper objectMapper;

    @Override
    public String execute(ExecutionContext ctx) throws Exception {
        AiTask task = ctx.getTask();
        Agent agent = ctx.getAgent();
        if (agent == null || agent.getCli() == null || agent.getCli().isBlank()) {
            throw new BizException("Agent 未配置 CLI 命令，无法以 cli 模式执行");
        }

        long timeoutSec = props.getExecutor().getTimeoutSec();
        ctx.getLog().accept("INFO", "CLI 执行器启动: " + agent.getCli() + " (model=" + agent.getModel() + ")");

        Map<String, Object> cfg = parseConfig(agent.getConfigJson());
        String promptMode = str(cfg.getOrDefault("promptMode", "stdin")); // stdin | file | arg
        String workDir = ctx.getWorkDir();

        // 准备 prompt（文件模式写到 worktree 内的临时文件）
        Path promptFile = null;
        String promptForCmd = ctx.getPrompt();
        if ("file".equalsIgnoreCase(promptMode)) {
            promptFile = Path.of(workDir, ".harness-prompt-" + task.getId() + ".txt");
            Files.writeString(promptFile, ctx.getPrompt(), StandardCharsets.UTF_8);
            promptForCmd = promptFile.toString();
        }

        List<String> command = buildCommand(agent, promptForCmd, workDir, cfg);
        ctx.getLog().accept("DEBUG", "执行命令: " + maskSecrets(String.join(" ", command), cfg));

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(new File(workDir));
        pb.redirectErrorStream(true);
        // 注入自定义环境变量
        applyEnv(pb, cfg);
        // 注入智能体所绑定模型的 API Key
        if (ctx.getModelEnv() != null) {
            pb.environment().putAll(ctx.getModelEnv());
        }
        Process process = pb.start();

        // stdin 模式：把 prompt 写进进程标准输入
        if ("stdin".equalsIgnoreCase(promptMode)) {
            try (OutputStream os = process.getOutputStream()) {
                os.write(ctx.getPrompt().getBytes(StandardCharsets.UTF_8));
                os.flush();
            } catch (IOException ignored) {
                // 进程可能已提前退出
            }
        }

        AtomicBoolean finished = new AtomicBoolean(false);
        StringBuilder output = new StringBuilder();
        // 流式读取输出
        Thread reader = new Thread(() -> streamOutput(process.getInputStream(), ctx, output), "agent-output-" + task.getId());
        reader.start();

        long deadline = System.currentTimeMillis() + timeoutSec * 1000;
        int exitCode = -1;
        try {
            while (true) {
                if (ctx.isCancelled()) {
                    ctx.getLog().accept("WARN", "收到取消信号，终止 Agent 进程");
                    process.destroyForcibly();
                    throw new InterruptedException("任务已取消");
                }
                if (!process.isAlive()) {
                    exitCode = process.exitValue();
                    break;
                }
                if (System.currentTimeMillis() > deadline) {
                    ctx.getLog().accept("ERROR", "执行超时(" + timeoutSec + "s)，终止 Agent 进程");
                    process.destroyForcibly();
                    throw new BizException("Agent 执行超时");
                }
                Thread.sleep(200);
            }
            reader.join(3000);
            finished.set(true);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            if (promptFile != null) {
                try { Files.deleteIfExists(promptFile); } catch (IOException ignored) {}
            }
        }

        if (exitCode != 0) {
            String tail = output.length() > 1000 ? output.substring(output.length() - 1000) : output.toString();
            throw new BizException("Agent CLI 退出码 " + exitCode + ": " + tail.trim());
        }
        // 尽力从输出中提取 token 用量（不同 CLI 输出格式不同，拿不到就保持未采集）
        fillUsage(output.toString(), ctx.getUsage());
        if (ctx.getUsage() == null || ctx.getUsage().isEmpty()) {
            ctx.getLog().accept("WARN", "CLI 输出中未找到 token 用量，本次不计入统计");
        }
        ctx.getLog().accept("SUCCESS", "Agent CLI 执行完成");
        return "cli://task/" + task.getId() + "/commit/" + headCommit(workDir);
    }

    /** 从 CLI 输出里尽力解析 token 用量（OpenAI 风格与 Anthropic 风格） */
    static void fillUsage(String text, com.xharness.dto.TokenUsage usage) {
        if (usage == null || text == null || text.isBlank()) return;
        java.util.regex.Matcher in = java.util.regex.Pattern
                .compile("\"(?:input_tokens|prompt_tokens)\"\\s*:\\s*(\\d+)").matcher(text);
        while (in.find()) usage.setInputTokens(Integer.valueOf(in.group(1)));
        java.util.regex.Matcher out = java.util.regex.Pattern
                .compile("\"(?:output_tokens|completion_tokens)\"\\s*:\\s*(\\d+)").matcher(text);
        while (out.find()) usage.setOutputTokens(Integer.valueOf(out.group(1)));
    }

    /** 构建命令行：优先用模板，否则用基础命令 + 参数 */
    private List<String> buildCommand(Agent agent, String promptForCmd, String workDir, Map<String, Object> cfg) {
        String cli = agent.getCli().trim();
        String model = agent.getModel() == null ? "" : agent.getModel();
        String template = props.getExecutor().getCliTemplate();

        String cmdStr;
        if (template != null && !template.isBlank()) {
            cmdStr = template
                    .replace("{cli}", cli)
                    .replace("{model}", model)
                    .replace("{prompt}", quote(promptForCmd))
                    .replace("{workdir}", quote(workDir))
                    .replace("{mcp}", str(cfg.getOrDefault("mcp", "")));
        } else {
            // 默认：cli [args] [--model model] [prompt]
            List<String> parts = new ArrayList<>(splitCommand(cli));
            @SuppressWarnings("unchecked")
            List<String> extra = cfg.get("args") instanceof List ? (List<String>) cfg.get("args") : List.of();
            parts.addAll(extra);
            if (!model.isBlank() && cfg.get("modelArg") != null) {
                parts.add(str(cfg.get("modelArg")));
                parts.add(model);
            }
            // file/arg 模式把 prompt 作为最后一个参数；stdin 模式不透传
            String mode = str(cfg.getOrDefault("promptMode", "stdin"));
            if ("arg".equalsIgnoreCase(mode) || "file".equalsIgnoreCase(mode)) {
                parts.add(promptForCmd);
            }
            return parts;
        }
        return splitCommand(cmdStr);
    }

    /** 按 shell 规则粗略切分命令（支持引号） */
    private List<String> splitCommand(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (char c : s.toCharArray()) {
            if (quote != 0) {
                if (c == quote) quote = 0; else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private void streamOutput(InputStream is, ExecutionContext ctx, StringBuilder sink) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                sink.append(line).append('\n');
                ctx.getLog().accept("INFO", line);
                ctx.emitTrace("text", line);
            }
        } catch (IOException ignored) {}
    }

    private void applyEnv(ProcessBuilder pb, Map<String, Object> cfg) {
        Object envObj = cfg.get("env");
        if (envObj instanceof Map<?, ?>) {
            ((Map<?, ?>) envObj).forEach((k, v) -> pb.environment().put(String.valueOf(k), String.valueOf(v)));
        }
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

    private Map<String, Object> parseConfig(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            log.warn("解析 Agent config_json 失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private String quote(String s) { return "\"" + s.replace("\"", "\\\"") + "\""; }

    private String maskSecrets(String cmd, Map<String, Object> cfg) {
        Object envObj = cfg.get("env");
        if (envObj instanceof Map<?, ?>) {
            String result = cmd;
            for (Object v : ((Map<?, ?>) envObj).values()) {
                String val = String.valueOf(v);
                if (val.length() > 4) result = result.replace(val, "******");
            }
            return result;
        }
        return cmd;
    }
}
