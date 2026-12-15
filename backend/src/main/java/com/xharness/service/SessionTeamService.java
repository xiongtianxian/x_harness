package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.BizException;
import com.xharness.dto.AgentBrief;
import com.xharness.dto.TeamAgentRequest;
import com.xharness.entity.Agent;
import com.xharness.entity.AgentMcp;
import com.xharness.entity.AgentSession;
import com.xharness.entity.Model;
import com.xharness.entity.SessionAgent;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.AgentMcpMapper;
import com.xharness.mapper.AgentSessionMapper;
import com.xharness.mapper.ModelMapper;
import com.xharness.mapper.SessionAgentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 会话智能体团队：一个会话可以挂 1..N 个智能体。
 * <p>
 * 协作模型：ordination 最小的是主控（LEAD），负责理解任务并给出执行基线；
 * 其余成员按顺序接力（上一个成员的产出作为下一个成员的输入），
 * 每个成员使用自己绑定的模型与 API Key。
 */
@Service
@RequiredArgsConstructor
public class SessionTeamService {

    private final SessionAgentMapper sessionAgentMapper;
    private final AgentSessionMapper sessionMapper;
    private final AgentMapper agentMapper;
    private final ModelMapper modelMapper;
    private final AgentMcpMapper agentMcpMapper;
    private final ModelService modelService;

    /** 会话绑定的团队（有序）；为空时回退到 agent_session.agent_id。Key 状态按查看者展示 */
    public List<AgentBrief> team(AgentSession session, Long viewerPersonId) {
        if (session == null) return List.of();
        // 可见性以「会话主人」为准：团队是会话的配置，不能因为换个发起人就被过滤掉
        Long owner = session.getPersonId();
        List<SessionAgent> rels = sessionAgentMapper.selectList(new LambdaQueryWrapper<SessionAgent>()
                .eq(SessionAgent::getSessionId, session.getId())
                .eq(SessionAgent::getEnabled, 1)
                .orderByAsc(SessionAgent::getOrd)
                .orderByAsc(SessionAgent::getId));
        List<AgentBrief> result = new ArrayList<>();
        for (SessionAgent rel : rels) {
            AgentBrief b = brief(rel.getAgentId(), owner, viewerPersonId);
            if (b == null) continue;
            b.setRole(rel.getRole());
            b.setRoleLabel(StringUtils.hasText(rel.getRoleLabel()) ? rel.getRoleLabel() : ("LEAD".equals(rel.getRole()) ? "主控" : "协作"));
            b.setOrd(rel.getOrd());
            result.add(b);
        }
        if (result.isEmpty() && session.getAgentId() != null) {
            AgentBrief b = brief(session.getAgentId(), owner, viewerPersonId);
            if (b != null) {
                b.setRole("LEAD");
                b.setRoleLabel("主控");
                b.setOrd(0);
                result.add(b);
            }
        }
        return result;
    }

    public List<AgentBrief> team(Long sessionId, Long viewerPersonId) {
        AgentSession s = sessionMapper.selectById(sessionId);
        return team(s, viewerPersonId);
    }

    /**
     * 解析本轮任务参战的智能体：
     * 优先用任务指定的 agentIds，否则用会话团队。
     * 可见性按会话主人判断，Key 状态按发起人判断——团队成员不会因换人派单而消失。
     */
    public List<AgentBrief> resolve(Long sessionId, String agentIdsCsv, Long viewerPersonId) {
        AgentSession session = sessionMapper.selectById(sessionId);
        List<AgentBrief> team = team(session, viewerPersonId);
        if (!StringUtils.hasText(agentIdsCsv)) return team;
        Long owner = session == null ? null : session.getPersonId();
        Set<Long> wanted = new LinkedHashSet<>();
        for (String part : agentIdsCsv.split(",")) {
            if (part.isBlank()) continue;
            try {
                wanted.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        if (wanted.isEmpty()) return team;
        List<AgentBrief> result = new ArrayList<>();
        for (Long id : wanted) {
            AgentBrief fromTeam = team.stream().filter(t -> Objects.equals(t.getId(), id)).findFirst().orElse(null);
            AgentBrief b = fromTeam != null ? fromTeam : brief(id, owner, viewerPersonId);
            if (b == null) continue;
            if (result.isEmpty()) {
                b.setRole("LEAD");
                b.setRoleLabel("主控");
                b.setOrd(0);
            } else if (b.getRoleLabel() == null) {
                b.setRole("MEMBER");
                b.setRoleLabel("协作");
                b.setOrd(result.size());
            }
            result.add(b);
        }
        return result.isEmpty() ? team : result;
    }

    /** 覆盖式设置会话团队，第一个自动成为主控。可见性按会话主人判断 */
    @Transactional
    public List<AgentBrief> setTeam(Long sessionId, List<TeamAgentRequest> members, Long viewerPersonId) {
        AgentSession session = sessionMapper.selectById(sessionId);
        if (session == null) throw new BizException("会话不存在");
        if (members == null || members.isEmpty()) throw new BizException("至少选择一个智能体");
        Long owner = session.getPersonId();
        // 去重并校验
        List<TeamAgentRequest> normalized = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (TeamAgentRequest m : members) {
            if (m == null || m.getAgentId() == null || !seen.add(m.getAgentId())) continue;
            Agent a = agentMapper.selectById(m.getAgentId());
            if (a == null || a.getStatus() == null || a.getStatus() != 1) {
                throw new BizException("智能体不存在或已停用: " + m.getAgentId());
            }
            requireVisible(a, owner);
            normalized.add(m);
        }
        if (normalized.isEmpty()) throw new BizException("至少选择一个可用智能体");

        sessionAgentMapper.delete(new LambdaQueryWrapper<SessionAgent>().eq(SessionAgent::getSessionId, sessionId));
        int i = 0;
        for (TeamAgentRequest m : normalized) {
            SessionAgent rel = new SessionAgent();
            rel.setSessionId(sessionId);
            rel.setAgentId(m.getAgentId());
            boolean lead = i == 0;
            rel.setRole(lead ? "LEAD" : (StringUtils.hasText(m.getRole()) ? m.getRole() : "MEMBER"));
            rel.setRoleLabel(StringUtils.hasText(m.getRoleLabel()) ? m.getRoleLabel() : (lead ? "主控" : "协作"));
            rel.setOrd(m.getOrd() != null ? m.getOrd() : i);
            rel.setEnabled(1);
            sessionAgentMapper.insert(rel);
            i++;
        }
        // 主控同步回 agent_session.agent_id，保持旧逻辑兼容
        AgentSession patch = new AgentSession();
        patch.setId(sessionId);
        patch.setAgentId(normalized.get(0).getAgentId());
        sessionMapper.updateById(patch);
        return team(sessionId, viewerPersonId);
    }

    /** 新建会话时写入默认团队（可见性按会话主人判断） */
    @Transactional
    public void initTeam(Long sessionId, List<Long> agentIds, Long fallbackAgentId, Long ownerPersonId) {
        List<Long> ids = new ArrayList<>();
        if (agentIds != null) {
            for (Long id : agentIds) {
                if (id != null && !ids.contains(id)) ids.add(id);
            }
        }
        if (ids.isEmpty() && fallbackAgentId != null) ids.add(fallbackAgentId);
        if (ids.isEmpty()) throw new BizException("请为该会话选择至少一个智能体");
        int i = 0;
        for (Long agentId : ids) {
            Agent a = agentMapper.selectById(agentId);
            if (a == null || a.getStatus() == null || a.getStatus() != 1) {
                throw new BizException("智能体不存在或已停用: " + agentId);
            }
            requireVisible(a, ownerPersonId);
            SessionAgent rel = new SessionAgent();
            rel.setSessionId(sessionId);
            rel.setAgentId(agentId);
            rel.setRole(i == 0 ? "LEAD" : "MEMBER");
            rel.setRoleLabel(i == 0 ? "主控" : (ids.size() == 2 && i == 1 ? "执行" : "协作"));
            rel.setOrd(i);
            rel.setEnabled(1);
            sessionAgentMapper.insert(rel);
            i++;
        }
    }

    /** 私有智能体只能被主人使用，别人即使知道 id 也不能拉进团队 */
    private void requireVisible(Agent a, Long personId) {
        if (a.getOwnerId() != null && !a.getOwnerId().equals(personId)) {
            throw new BizException(403, "智能体「" + a.getName() + "」是其他用户的私有智能体，无法使用");
        }
    }

    /**
     * 智能体简要视图。
     *
     * @param visibilityPersonId 可见性口径：null 表示不过滤（历史回溯用），否则限定为内置或该人的私有智能体
     * @param keyPersonId        展示谁的 Key 配置状态（任务发起人 / 当前查看者）
     */
    public AgentBrief brief(Long agentId, Long visibilityPersonId, Long keyPersonId) {
        if (agentId == null) return null;
        Agent a = agentMapper.selectById(agentId);
        if (a == null || a.getStatus() == null || a.getStatus() != 1) return null;
        if (visibilityPersonId != null && a.getOwnerId() != null
                && !a.getOwnerId().equals(visibilityPersonId)) return null;
        AgentBrief b = new AgentBrief();
        b.setId(a.getId());
        b.setName(a.getName());
        b.setIcon(StringUtils.hasText(a.getIcon()) ? a.getIcon() : "🤖");
        b.setDescription(a.getDescription());
        b.setModelId(a.getModelId());
        b.setBuiltin(a.getBuiltin() == null ? 0 : a.getBuiltin());
        b.setOwnerId(a.getOwnerId());
        b.setRole("MEMBER");
        b.setRoleLabel("协作");
        b.setOrd(0);
        if (a.getModelId() != null) {
            Model m = modelMapper.selectById(a.getModelId());
            if (m != null) {
                b.setModelName(m.getName());
                b.setModelKey(m.getModelKey());
                b.setKeyConfigured(modelService.hasKey(m.getId(), keyPersonId));
            }
        }
        if (b.getKeyConfigured() == null) b.setKeyConfigured(false);
        b.setMcpCount(Math.toIntExact(agentMcpMapper.selectCount(new LambdaQueryWrapper<AgentMcp>()
                .eq(AgentMcp::getAgentId, agentId).eq(AgentMcp::getEnabled, 1))));
        return b;
    }

    public AgentBrief brief(Long agentId, Long personId) {
        return brief(agentId, personId, personId);
    }

    /** 任务 agentIds 快照 → 简要视图（第一个视为主控）；历史回溯不按可见性过滤，避免记录断链 */
    public List<AgentBrief> briefsOf(String csv, Long keyPersonId) {
        List<AgentBrief> list = new ArrayList<>();
        if (!StringUtils.hasText(csv)) return list;
        Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(s -> {
            try {
                AgentBrief b = brief(Long.parseLong(s), null, keyPersonId);
                if (b != null) list.add(b);
            } catch (NumberFormatException ignored) {
            }
        });
        for (int i = 0; i < list.size(); i++) {
            AgentBrief b = list.get(i);
            b.setOrd(i);
            if (i == 0) {
                b.setRole("LEAD");
                b.setRoleLabel("主控");
            } else {
                b.setRole("MEMBER");
                b.setRoleLabel(list.size() == 2 ? "执行" : (i == list.size() - 1 ? "审查" : "执行"));
            }
        }
        return list;
    }
}
