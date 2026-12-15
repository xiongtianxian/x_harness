package com.xharness.executor;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 桩执行器：模拟 Agent 执行过程，用于开箱即用地跑通全链路。
 * 会把最终下发的「提示词 + 业务上下文」完整打印出来，便于核对智能体配置是否生效；
 * 并返回一段 Markdown 格式的回复正文，供对话窗口直接展示。
 * <b>注意：本执行器不会修改任何文件</b>，只适合离线验证链路。默认执行面已切到 orca，
 * 若看到任务「跑完了但代码没变」，先确认 harness.executor.mode 没被误配成 stub。
 * harness.executor.mode=stub 时激活；仅在完全没有配置该属性时兜底装配。
 */
@Slf4j
@Component("stubAgentExecutor")
@ConditionalOnProperty(name = "harness.executor.mode", havingValue = "stub", matchIfMissing = true)
public class StubAgentExecutor implements AgentExecutor {

    @Override
    public String execute(ExecutionContext ctx) throws Exception {
        String agentName = ctx.getAgent() == null ? "未知智能体" : ctx.getAgent().getName();
        String role = ctx.getRoleLabel() == null ? "执行" : ctx.getRoleLabel();
        String model = ctx.getModelName() != null ? ctx.getModelName() : (ctx.getModelKey() == null ? "未绑定模型" : ctx.getModelKey());
        int mcpCount = ctx.getMcpServers() == null ? 0 : ctx.getMcpServers().size();

        ctx.getLog().accept("INFO", "桩执行器启动，工作目录: " + ctx.getWorkDir());
        ctx.getLog().accept("INFO", "智能体: " + agentName + " | 角色: " + role + " | 模型: " + model
                + " | MCP: " + mcpCount + " 个 | Key: " + (ctx.getModelEnv() != null && !ctx.getModelEnv().isEmpty() ? "已注入" : "未配置"));
        if (ctx.getPriorOutputs() != null) {
            ctx.getLog().accept("INFO", "已接收上游成员产出 " + ctx.getPriorOutputs().length() + " 字符");
        }
        ctx.getLog().accept("DEBUG", "下发指令:\n" + ctx.fullPrompt());

        String[] steps = teamSteps(role);
        for (String step : steps) {
            if (ctx.isCancelled()) {
                ctx.getLog().accept("WARN", "任务被取消，桩执行器中止");
                throw new InterruptedException("任务已取消");
            }
            Thread.sleep(500);
            ctx.getLog().accept("INFO", step);
            ctx.emitTrace("info", step);
        }

        // 模拟产出文档：主控写入 docs/tasks/，验证「文档即上下文」闭环
        String docFile = writeDoc(ctx, agentName, role);
        if (docFile != null) {
            ctx.getLog().accept("INFO", "已写入文档: " + docFile);
        }
        if (ctx.isCancelled()) throw new InterruptedException("任务已取消");
        ctx.getLog().accept("SUCCESS", "任务执行完成（桩实现）");

        StringBuilder sb = new StringBuilder();
        sb.append("### ").append(agentName).append(" · ").append(role).append("\n\n");
        sb.append("> 模型 `").append(model).append("` ｜ MCP ").append(mcpCount).append(" 个 ｜ 分支 `")
                .append(ctx.getTask() == null ? "-" : ctx.getTask().getBranchName()).append("`\n\n");
        if (ctx.isTeamMode() && ctx.getPriorOutputs() != null) {
            sb.append("已在上一棒产出基础上继续推进，未重复已完成的工作。\n\n");
        }
        sb.append("**本次完成**\n\n");
        sb.append("- 阅读 `").append(ctx.getDocPath() == null ? "docs/" : ctx.getDocPath())
                .append("` 下已归档文档，确认业务上下文\n");
        sb.append("- 按提示词职责拆解任务并落地改动（桩模式为模拟执行）\n");
        if (docFile != null) {
            sb.append("- 归档过程文档 `").append(docFile).append("`\n");
        }
        sb.append("\n**下一步建议**\n\n");
        sb.append("1. 切换到 `orca` 执行模式（`harness.executor.mode=orca`），由真实模型落地代码\n");
        sb.append("2. 在模型页为该智能体绑定的模型配置 API Key，确保 Key 就绪\n");
        sb.append("\n```text\n任务 #").append(ctx.getTask() == null ? "-" : ctx.getTask().getId())
                .append(" 由 ").append(agentName).append(" 处理完毕\n```");
        return sb.toString();
    }

    private String[] teamSteps(String role) {
        if (role.contains("审查")) {
            return new String[]{"读取本次改动与文档...", "按正确性/边界/安全/可维护性审查...", "生成审查报告..."};
        }
        if (role.contains("主控") || role.contains("规划")) {
            return new String[]{"分析需求与项目上下文...", "拆分执行步骤并确认影响范围...", "给出执行基线..."};
        }
        return new String[]{"分析项目上下文与文档...", "按提示词职责生成改动与文档...", "写入文档目录..."};
    }

    /** 桩模式也会真的写一份 Markdown，用于验证文档归档链路 */
    private String writeDoc(ExecutionContext ctx, String agentName, String role) {
        try {
            if (ctx.getWorkDir() == null || ctx.getTask() == null) return null;
            String dir = ctx.getDocPath() == null ? "docs/" : ctx.getDocPath();
            if (!dir.endsWith("/")) dir = dir + "/";
            Path file = Paths.get(ctx.getWorkDir(), dir, "tasks", "task-" + ctx.getTask().getId() + "-" + safe(agentName) + ".md");
            Files.createDirectories(file.getParent());
            String content = "# 任务 #" + ctx.getTask().getId() + " 执行记录\n\n"
                    + "- 智能体：" + agentName + "（" + role + "）\n"
                    + "- 模型：" + (ctx.getModelName() == null ? "-" : ctx.getModelName()) + "\n"
                    + "- 分支：" + ctx.getTask().getBranchName() + "\n"
                    + "- 生成时间：" + java.time.LocalDateTime.now() + "\n\n"
                    + "## 任务要求\n\n" + ctx.getTask().getPrompt() + "\n\n"
                    + "## 说明\n\n本文件由桩执行器生成，用于验证「文档即上下文」归档链路；"
                    + "切换到 orca 执行模式后将由真实模型产出业务文档。\n";
            Files.writeString(file, content, StandardCharsets.UTF_8);
            return dir + "tasks/task-" + ctx.getTask().getId() + "-" + safe(agentName) + ".md";
        } catch (Exception e) {
            log.debug("桩执行器写文档失败: {}", e.getMessage());
            return null;
        }
    }

    private String safe(String s) {
        return s == null ? "agent" : s.replaceAll("[\\\\/:*?\"<>|\\s]", "_");
    }
}
