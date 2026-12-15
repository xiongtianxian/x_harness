package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.config.HarnessProperties;
import com.xharness.dto.AgentBrief;
import com.xharness.entity.Agent;
import com.xharness.entity.AgentSession;
import com.xharness.entity.AiTask;
import com.xharness.entity.Memory;
import com.xharness.entity.Project;
import com.xharness.entity.Skill;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.MemoryMapper;
import com.xharness.mcp.McpServerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话上下文用量估算：按「系统提示词 / 工具及 MCP / 对话消息 / 记忆与历史 / 技能 / 项目上下文」
 * 六类拆分当前会话里会被注入模型的内容，给出 token 估算与占比（参考 Trae 的上下文用量面板）。
 * <p>
 * 说明：这是按当前配置与历史数据的估算值，用于让用户看清 token 花在哪，不追求与某次实际请求逐字一致。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContextUsageService {

    private final SessionService sessionService;
    private final ProjectService projectService;
    private final SessionTeamService teamService;
    private final AgentMapper agentMapper;
    private final AiTaskMapper taskMapper;
    private final MemoryMapper memoryMapper;
    private final SkillService skillService;
    private final McpServerService mcpServerService;
    private final ContractService contractService;
    private final MemoryConfigService memoryConfigService;
    private final HarnessProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public Map<String, Object> usage(Long sessionId, Long viewerId) {
        AgentSession session = sessionService.get(sessionId);
        Project project = projectService.get(session.getProjectId());
        List<AgentBrief> team = teamService.team(sessionId, viewerId);

        long system = 0;
        long tools = 0;
        long skills = 0;
        long memory = 0;
        long projectCtx = 0;
        long messages = 0;

        // 1) 系统提示词 + 内置工具
        for (AgentBrief b : team) {
            Agent a = agentMapper.selectById(b.getId());
            if (a == null) continue;
            system += tokens(a.getSystemPrompt());
            system += 200; // 身份/协作/工具段的固定模板估算
            tools += tokens(a.getBuiltinTools());
        }
        // 2) MCP 工具定义（受项目业务库开关影响）
        try {
            tools += tokens(objectMapper.writeValueAsString(mcpServerService.tools(project.getId())));
        } catch (Exception ignored) {
            // 序列化失败不影响展示
        }
        // 3) 技能：按当前注入策略估算（smart 只给 topK 个简述）
        for (AgentBrief b : team) {
            List<Skill> list = skillService.enabledOf(b.getId());
            if (list.isEmpty()) continue;
            String mode = props.getSkills().getInjectMode();
            int topK = Math.max(1, props.getSkills().getTopK());
            for (int i = 0; i < list.size(); i++) {
                Skill s = list.get(i);
                if ("all".equalsIgnoreCase(mode)) {
                    skills += tokens(s.getName()) + tokens(s.getUsageHint()) + 20;
                } else if ("index".equalsIgnoreCase(mode)) {
                    skills += tokens(s.getName()) + 2;
                } else {
                    skills += i < topK
                            ? tokens(s.getName()) + Math.min(tokens(s.getUsageHint()), 80) + 16
                            : tokens(s.getName()) + 2;
                }
            }
        }
        // 4) 记忆与历史同类结论
        try {
            int topK = Math.max(1, memoryConfigService.topK());
            List<Memory> mems = memoryMapper.selectList(new LambdaQueryWrapper<Memory>()
                    .eq(Memory::getIsDeleted, 0)
                    .eq(Memory::getStatus, "APPROVED")
                    .eq(Memory::getMemoryType, "PROJECT")
                    .eq(Memory::getProjectId, project.getId())
                    .orderByDesc(Memory::getId)
                    .last("limit " + topK));
            for (Memory m : mems) memory += tokens(m.getTitle()) + tokens(m.getContent()) + 10;
            memory += 300; // 命中历史同类任务结论时的估算
        } catch (Exception e) {
            log.debug("上下文统计-记忆读取失败: {}", e.getMessage());
        }
        // 5) 项目上下文：需求契约（注入时截断 6000 字）
        try {
            String contract = contractService.latestContent(project.getId());
            if (contract != null) projectCtx += Math.min(tokens(contract), 1500);
        } catch (Exception ignored) {
            // 无契约时忽略
        }
        // 6) 对话消息：本会话历史 prompt + 结论正文
        try {
            List<AiTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                    .eq(AiTask::getSessionId, sessionId)
                    .select(AiTask::getId, AiTask::getPrompt, AiTask::getResultText));
            for (AiTask t : tasks) {
                messages += tokens(t.getPrompt()) + tokens(t.getResultText());
            }
        } catch (Exception e) {
            log.debug("上下文统计-消息读取失败: {}", e.getMessage());
        }

        long window = props.getContextWindowTokens() <= 0 ? 128000 : props.getContextWindowTokens();
        long total = system + tools + skills + memory + projectCtx + messages;

        List<Map<String, Object>> segments = new ArrayList<>();
        segments.add(seg("system", "系统提示词", system, window));
        segments.add(seg("tools", "工具及 MCP", tools, window));
        segments.add(seg("messages", "对话消息", messages, window));
        segments.add(seg("memory", "记忆与历史", memory, window));
        segments.add(seg("skills", "技能", skills, window));
        segments.add(seg("project", "项目上下文", projectCtx, window));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowTokens", window);
        out.put("totalTokens", total);
        out.put("percent", round1(total * 100.0 / window));
        out.put("segments", segments);
        return out;
    }

    private Map<String, Object> seg(String key, String label, long tokens, long window) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("tokens", tokens);
        m.put("percent", round1(tokens * 100.0 / window));
        return m;
    }

    private double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    /** 粗略 token 估算：中文 1 token/字，其他约 4 字符/token */
    private long tokens(String s) {
        if (s == null || s.isEmpty()) return 0;
        long zh = 0;
        long other = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) zh++;
            else other++;
        }
        return zh + Math.round(other / 4.0);
    }
}
