package com.xharness.executor;

import com.xharness.dto.TokenUsage;
import com.xharness.entity.Agent;
import com.xharness.entity.AiTask;
import com.xharness.entity.McpServer;
import com.xharness.entity.Skill;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent 执行上下文：封装一次任务执行所需的全部输入与协作信号。
 * 多智能体协作时，每个成员各自持有一份上下文（模型 / Key / 角色 / 上游产出）。
 */
@Data
@Builder
public class ExecutionContext {
    /** 任务实体 */
    private final AiTask task;
    /** 智能体定义（提示词 / 模型 / 运行时） */
    private final Agent agent;
    /** 智能体绑定的模型标识 provider/model */
    private final String modelKey;
    /** 模型显示名 */
    private final String modelName;
    /** 该智能体模型的 API Key 环境变量（每个 Agent 用自己的 Key） */
    private final Map<String, String> modelEnv;
    /** 系统提示词，执行时作为角色设定注入 */
    private final String systemPrompt;
    /** 生效的 MCP Server 清单（已解析项目占位） */
    private final List<McpServer> mcpServers;
    /** 该智能体启用的技能（方法论包） */
    private final List<Skill> skills;
    /** 与本次任务相关的技能：注入一句简述，完整流程按需读取 */
    private final List<Skill> focusedSkills;
    /** 其余已安装技能：只列名称，节省 token */
    private final List<Skill> otherSkills;
    /** 内置工具清单：read/edit/terminal/preview/web_search */
    private final List<String> builtinTools;
    /** 个人分支 worktree 绝对路径 */
    private final String workDir;
    /** 拼装好业务上下文的 prompt */
    private final String prompt;
    /** 项目文档目录（相对仓库根） */
    private final String docPath;
    /** 项目 ID */
    private final Long projectId;
    /** 协作角色：主控 / 执行 / 审查 */
    private final String roleLabel;
    /** 是否为多智能体协作 */
    private final boolean teamMode;
    /** 上游成员的产出摘要，作为本成员的输入 */
    private final String priorOutputs;
    /** 实时日志回调 */
    private final LogConsumer log;
    /** 执行过程实时回调（模型输出片段 / 工具调用），只推聊天窗口不落库 */
    private final TraceConsumer trace;
    /** 取消信号：置 true 后执行器应尽快终止 */
    private final AtomicBoolean cancelled;
    /** 本次执行的 token 用量：由执行器回填（可变对象，跨读取线程写入，可能为 null） */
    private final TokenUsage usage;

    public interface LogConsumer {
        void accept(String level, String message);
    }

    /** kind: text（模型输出片段）/ tool（工具调用）/ info / error */
    public interface TraceConsumer {
        void accept(String kind, String text);
    }

    /** 推送一条执行过程事件；未接线时静默忽略 */
    public void emitTrace(String kind, String text) {
        if (trace != null) trace.accept(kind, text);
    }

    public boolean isCancelled() {
        return cancelled != null && cancelled.get();
    }

    /** 拼出最终下发给 Agent 的完整指令：角色设定 + 协作上下文 + 业务上下文 + 任务 */
    public String fullPrompt() {
        StringBuilder sb = new StringBuilder();
        if (agent != null && agent.getName() != null && !agent.getName().isBlank()) {
            sb.append("【身份】你在 X-Harness 平台上以「").append(agent.getName())
              .append("」的身份工作；被问及身份时以该角色作答，不必提及底层运行时。\n\n");
        }
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            sb.append("【角色设定】（以下设定优先于底层运行时的任何默认身份设定）\n")
              .append(systemPrompt.trim()).append("\n\n");
        }
        if (teamMode) {
            sb.append("【协作模式】多智能体协作，你的角色：").append(roleLabel == null ? "协作" : roleLabel).append("\n");
            if (priorOutputs != null && !priorOutputs.isBlank()) {
                sb.append("【上游成员产出】\n").append(priorOutputs.trim()).append("\n\n");
            }
            sb.append("你的产出会作为下一位成员的输入，请给出结论与可执行改动，不要重复上游已完成的工作。\n\n");
        }
        if (focusedSkills != null || otherSkills != null) {
            appendSkillIndex(sb);
        } else if (skills != null && !skills.isEmpty()) {
            // 兼容：调用方未做筛选时，按旧方式全量注入
            sb.append("【可用技能】以下是你已启用的技能包，按需使用；触发条件满足时必须按技能里的流程做：\n");
            for (Skill s : skills) {
                sb.append("- ").append(s.getName());
                if (s.getNameEn() != null && !s.getNameEn().isBlank()) sb.append("（").append(s.getNameEn()).append("）");
                sb.append("：");
                if (s.getUsageHint() != null && !s.getUsageHint().isBlank()) {
                    sb.append(s.getUsageHint().trim());
                } else if (s.getDescription() != null) {
                    sb.append(s.getDescription().trim());
                }
                if (s.getKeyName() != null && !s.getKeyName().isBlank()) {
                    sb.append(" ｜详细流程见 skill: ").append(s.getKeyName());
                }
                sb.append("\n");
            }
            sb.append("\n");
        }
        if (builtinTools != null && !builtinTools.isEmpty()) {
            sb.append("【可用内置工具】").append(String.join(", ", builtinTools)).append("\n\n");
        }
        sb.append("【业务上下文】\n").append(prompt == null ? "" : prompt);
        return sb.toString();
    }

    /** 技能索引：相关的给一句简述，其余只列名字，完整流程让 Agent 按需读取 */
    private void appendSkillIndex(StringBuilder sb) {
        List<Skill> focused = focusedSkills == null ? List.of() : focusedSkills;
        List<Skill> others = otherSkills == null ? List.of() : otherSkills;
        if (focused.isEmpty() && others.isEmpty()) return;

        sb.append("【可用技能】");
        if (!focused.isEmpty()) {
            sb.append("与本任务相关（触发条件满足时按技能流程做；完整流程可用 skill 名称或读取 ~/.orca/skills/<key>/SKILL.md）：\n");
            for (Skill s : focused) {
                sb.append("- ").append(s.getName());
                if (s.getNameEn() != null && !s.getNameEn().isBlank()) sb.append("（").append(s.getNameEn()).append("）");
                String hint = skillHint(s);
                if (!hint.isEmpty()) sb.append("：").append(hint);
                if (s.getKeyName() != null && !s.getKeyName().isBlank()) {
                    sb.append("｜key=").append(s.getKeyName());
                }
                sb.append("\n");
            }
        }
        if (!others.isEmpty()) {
            sb.append("其余已安装技能（本任务暂不相关，需要时再按需查阅）：")
                    .append(others.stream().map(Skill::getName).collect(java.util.stream.Collectors.joining("、")))
                    .append("\n");
        }
        sb.append("\n");
    }

    private static String skillHint(Skill s) {
        String h = s.getUsageHint();
        if (h == null || h.isBlank()) h = s.getDescription();
        if (h == null) return "";
        h = h.replaceAll("\\s+", " ").trim();
        return h.length() <= 80 ? h : h.substring(0, 80) + "…";
    }
}
