package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.xharness.common.BizException;
import com.xharness.dto.AgentDetail;
import com.xharness.entity.Agent;
import com.xharness.entity.AgentMcp;
import com.xharness.entity.AgentSession;
import com.xharness.entity.McpServer;
import com.xharness.entity.Model;
import com.xharness.entity.SessionAgent;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.AgentMcpMapper;
import com.xharness.mapper.AgentSessionMapper;
import com.xharness.mapper.McpServerMapper;
import com.xharness.mapper.ModelMapper;
import com.xharness.mapper.SessionAgentMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 智能体服务：智能体 = 提示词 + 模型 + 一组 MCP + 一组内置工具。
 * 执行时由这里解析出运行时需要的模型标识与 MCP 清单。
 */
@Service
@RequiredArgsConstructor
public class AgentService {

    private final AgentMapper agentMapper;
    private final AgentMcpMapper agentMcpMapper;
    private final McpServerMapper mcpServerMapper;
    private final ModelMapper modelMapper;
    private final SessionAgentMapper sessionAgentMapper;
    private final AgentSessionMapper agentSessionMapper;
    private final ModelService modelService;
    private final SkillService skillService;
    private final AccessService access;

    public List<AgentDetail> list(Long personId) {
        List<Agent> agents = agentMapper.selectList(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getStatus, 1)
                .and(w -> w.isNull(Agent::getOwnerId).or().eq(Agent::getOwnerId, personId))
                .orderByDesc(Agent::getBuiltin)
                .orderByAsc(Agent::getId));
        List<AgentDetail> result = new ArrayList<>();
        for (Agent a : agents) {
            result.add(toDetail(a, true, personId));
        }
        return result;
    }

    public Agent getRaw(Long id) {
        Agent a = agentMapper.selectById(id);
        if (a == null) throw new BizException("智能体不存在");
        return a;
    }

    /** 当前用户可见的智能体：平台内置，或自己创建的 */
    public Agent getVisible(Long id, Long personId) {
        Agent a = getRaw(id);
        if (a.getOwnerId() != null && !a.getOwnerId().equals(personId)) {
            throw new BizException(403, "这是其他用户的私有智能体，你无权访问");
        }
        return a;
    }

    public AgentDetail get(Long id, Long personId) {
        return toDetail(getVisible(id, personId), true, personId);
    }

    /** 当前用户可见的智能体 id 集合，用于校验任务/会话里选的智能体是否合法 */
    public boolean visible(Long agentId, Long personId) {
        if (agentId == null) return false;
        Agent a = agentMapper.selectById(agentId);
        if (a == null || a.getStatus() == null || a.getStatus() != 1) return false;
        return a.getOwnerId() == null || a.getOwnerId().equals(personId);
    }

    @Transactional
    public Long create(AgentDetail d, Long personId) {
        Agent a = fromDetail(d);
        a.setId(null);
        if (!StringUtils.hasText(a.getSystemPrompt())) {
            throw new BizException("请填写提示词：智能体的职责由提示词定义");
        }
        if (!StringUtils.hasText(a.getRuntime())) a.setRuntime("ORCA");
        if (a.getStatus() == null) a.setStatus(1);
        // 用户新建的一律是私有智能体，只有自己能看到
        a.setBuiltin(0);
        a.setOwnerId(personId);
        agentMapper.insert(a);
        bindMcp(a.getId(), d.getMcpServerIds());
        if (d.getSkillIds() != null) skillService.setAgentSkills(a.getId(), d.getSkillIds());
        return a.getId();
    }

    @Transactional
    public void update(Long id, AgentDetail d, Long personId) {
        Agent old = getVisible(id, personId);
        requireEditable(old, personId);
        Agent a = fromDetail(d);
        a.setId(old.getId());
        a.setBuiltin(old.getBuiltin());
        a.setOwnerId(old.getOwnerId());
        agentMapper.updateById(a);
        if (d.getMcpServerIds() != null) {
            bindMcp(id, d.getMcpServerIds());
        }
        if (d.getSkillIds() != null) {
            skillService.setAgentSkills(id, d.getSkillIds());
        }
    }

    @Transactional
    public void delete(Long id, Long personId) {
        Agent old = getVisible(id, personId);
        requireEditable(old, personId);
        if (old.getBuiltin() != null && old.getBuiltin() == 1) {
            throw new BizException(403, "系统内置智能体不可删除：已有会话与任务引用它，删除会导致历史记录断链");
        }
        // 级联清理会话团队引用，避免会话指向已删除的智能体
        sessionAgentMapper.delete(new LambdaQueryWrapper<SessionAgent>().eq(SessionAgent::getAgentId, id));
        agentSessionMapper.update(null, new LambdaUpdateWrapper<AgentSession>()
                .eq(AgentSession::getAgentId, id)
                .set(AgentSession::getAgentId, null));
        agentMapper.deleteById(id);
        agentMcpMapper.delete(new LambdaQueryWrapper<AgentMcp>().eq(AgentMcp::getAgentId, id));
        skillService.setAgentSkills(id, List.of());
    }

    /**
     * 编辑权限：
     * <ul>
     *   <li>系统内置：仅管理员可改（内置是平台资产，普通用户只读）</li>
     *   <li>私有智能体：只有本人可改，管理员也不越界</li>
     * </ul>
     */
    private void requireEditable(Agent a, Long personId) {
        if (a.getBuiltin() != null && a.getBuiltin() == 1) {
            if (!access.isAdmin(personId)) {
                throw new BizException(403, "系统内置智能体仅管理员可修改，如需自定义请复制一份为自己的智能体");
            }
            return;
        }
        if (a.getOwnerId() == null || !a.getOwnerId().equals(personId)) {
            throw new BizException(403, "只能修改自己创建的智能体");
        }
    }

    /** 重建 MCP 绑定 */
    private void bindMcp(Long agentId, List<Long> mcpIds) {
        agentMcpMapper.delete(new LambdaQueryWrapper<AgentMcp>().eq(AgentMcp::getAgentId, agentId));
        if (mcpIds == null) return;
        for (Long mcpId : mcpIds) {
            if (mcpId == null) continue;
            AgentMcp rel = new AgentMcp();
            rel.setAgentId(agentId);
            rel.setMcpServerId(mcpId);
            rel.setEnabled(1);
            agentMcpMapper.insert(rel);
        }
    }

    /**
     * 解析执行期真正生效的 MCP 清单：
     * 过滤掉停用的、项目级但不属于本项目的，并把 {projectId} 占位替换成实际值。
     * <p>
     * 内置 MCP 需要鉴权：会把本次任务的 taskId / actorId 和受限 token 拼进 URL，
     * 既保证 MCP 端点不再匿名开放，也让 SQL 审计能定位到具体任务与执行人。
     */
    public List<McpServer> runtimeMcp(Long agentId, Long projectId, String publicBaseUrl,
                                      Long taskId, Long actorId, String token) {
        if (agentId == null) return List.of();
        List<AgentMcp> rels = agentMcpMapper.selectList(new LambdaQueryWrapper<AgentMcp>()
                .eq(AgentMcp::getAgentId, agentId)
                .eq(AgentMcp::getEnabled, 1));
        List<McpServer> result = new ArrayList<>();
        for (AgentMcp rel : rels) {
            McpServer s = mcpServerMapper.selectById(rel.getMcpServerId());
            if (s == null || s.getStatus() == null || s.getStatus() != 1) continue;
            if ("PROJECT".equals(s.getScope()) && !Objects.equals(s.getProjectId(), projectId)) continue;
            if (StringUtils.hasText(s.getUrl())) {
                McpServer copy = new McpServer();
                copy.setId(s.getId());
                copy.setName(s.getName());
                copy.setDescription(s.getDescription());
                copy.setType(s.getType());
                copy.setCommand(s.getCommand());
                copy.setArgsJson(s.getArgsJson());
                copy.setEnvJson(s.getEnvJson());
                copy.setScope(s.getScope());
                copy.setProjectId(s.getProjectId());
                copy.setBuiltin(s.getBuiltin());
                String url = s.getUrl()
                        .replace("{projectId}", String.valueOf(projectId))
                        .replace("{taskId}", taskId == null ? "" : String.valueOf(taskId))
                        .replace("{actorId}", actorId == null ? "" : String.valueOf(actorId));
                url = absolutize(url, publicBaseUrl);
                // 只给平台内置 MCP 追加鉴权参数，避免污染第三方 MCP 的地址
                if (StringUtils.hasText(token) && url.contains("/api/mcp/")) {
                    url = appendQuery(url, "token", token,
                            "taskId", taskId == null ? null : String.valueOf(taskId),
                            "actorId", actorId == null ? null : String.valueOf(actorId));
                }
                copy.setUrl(url);
                result.add(copy);
            } else {
                result.add(s);
            }
        }
        return result;
    }

    /** 相对地址补上平台域名；内置 MCP 若写死 localhost/127.0.0.1，则替换成平台对外地址 */
    private String absolutize(String url, String publicBaseUrl) {
        if (!StringUtils.hasText(publicBaseUrl)) return url;
        String base = publicBaseUrl.replaceAll("/+$", "");
        if (url.startsWith("/")) return base + url;
        if (url.matches("^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?/.*")) {
            return base + url.replaceFirst("^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?", "");
        }
        return url;
    }

    private String appendQuery(String url, String... kv) {
        StringBuilder sb = new StringBuilder(url);
        char sep = url.contains("?") ? '&' : '?';
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (!StringUtils.hasText(kv[i + 1])) continue;
            sb.append(sep).append(kv[i]).append('=')
                    .append(java.net.URLEncoder.encode(kv[i + 1], java.nio.charset.StandardCharsets.UTF_8));
            sep = '&';
        }
        return sb.toString();
    }

    /** 校验当前用户能否编辑某个智能体（内置→管理员；私有→本人），供技能等关联资源复用 */
    public void requireEditable(Long agentId, Long personId) {
        requireEditable(getVisible(agentId, personId), personId);
    }

    private AgentDetail toDetail(Agent a, boolean withMcp, Long personId) {
        AgentDetail d = new AgentDetail();
        d.setId(a.getId());
        d.setName(a.getName());
        d.setDescription(a.getDescription());
        d.setIcon(a.getIcon());
        d.setSystemPrompt(a.getSystemPrompt());
        d.setModelId(a.getModelId());
        d.setBuiltinTools(a.getBuiltinTools());
        d.setBuiltinToolList(StringUtils.hasText(a.getBuiltinTools())
                ? Arrays.asList(a.getBuiltinTools().split("\\s*,\\s*"))
                : List.of());
        d.setRuntime(StringUtils.hasText(a.getRuntime()) ? a.getRuntime() : "ORCA");
        d.setStatus(a.getStatus());
        d.setUpdatedAt(a.getUpdatedAt());
        if (a.getModelId() != null) {
            Model m = modelMapper.selectById(a.getModelId());
            if (m != null) {
                d.setModelName(m.getName());
                d.setModelKey(m.getModelKey());
                d.setModelProvider(m.getProvider());
                d.setKeyConfigured(modelService.hasKey(m.getId(), personId));
            }
        }
        if (d.getKeyConfigured() == null) d.setKeyConfigured(false);
        int builtin = a.getBuiltin() == null ? 0 : a.getBuiltin();
        d.setBuiltin(builtin);
        d.setOwnerId(a.getOwnerId());
        // 内置：管理员可改；私有：只有本人可改
        d.setEditable(builtin == 1 ? access.isAdmin(personId)
                : (a.getOwnerId() != null && a.getOwnerId().equals(personId)));
        if (withMcp) {
            List<AgentMcp> rels = agentMcpMapper.selectList(new LambdaQueryWrapper<AgentMcp>()
                    .eq(AgentMcp::getAgentId, a.getId()));
            List<Long> ids = new ArrayList<>();
            List<McpServer> servers = new ArrayList<>();
            for (AgentMcp rel : rels) {
                McpServer s = mcpServerMapper.selectById(rel.getMcpServerId());
                if (s != null) {
                    ids.add(s.getId());
                    servers.add(s);
                }
            }
            d.setMcpServerIds(ids);
            d.setMcpServers(servers);
            d.setMcpCount(servers.size());

            List<com.xharness.entity.Skill> skills = skillService.enabledOf(a.getId());
            skills.forEach(s -> s.setContent(null));
            d.setSkills(skills);
            d.setSkillIds(skills.stream().map(com.xharness.entity.Skill::getId).toList());
        }
        return d;
    }

    private Agent fromDetail(AgentDetail d) {
        Agent a = new Agent();
        a.setName(d.getName());
        a.setDescription(d.getDescription());
        a.setIcon(d.getIcon());
        a.setSystemPrompt(d.getSystemPrompt());
        a.setModelId(d.getModelId());
        a.setBuiltinTools(d.getBuiltinTools());
        a.setRuntime(d.getRuntime());
        a.setStatus(d.getStatus());
        return a;
    }
}
