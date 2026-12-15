package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.BizException;
import com.xharness.dto.SessionCreateRequest;
import com.xharness.entity.AgentSession;
import com.xharness.entity.AiTask;
import com.xharness.entity.Person;
import com.xharness.entity.Project;
import com.xharness.entity.ProjectMember;
import com.xharness.entity.SessionAgent;
import com.xharness.entity.TaskAgentRun;
import com.xharness.entity.TaskFile;
import com.xharness.entity.TaskLog;
import com.xharness.entity.TaskMemory;
import com.xharness.entity.TaskQuestion;
import com.xharness.mapper.AgentSessionMapper;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.PersonMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.mapper.ProjectMemberMapper;
import com.xharness.mapper.SessionAgentMapper;
import com.xharness.mapper.TaskAgentRunMapper;
import com.xharness.mapper.TaskFileMapper;
import com.xharness.mapper.TaskLogMapper;
import com.xharness.mapper.TaskMemoryMapper;
import com.xharness.mapper.TaskQuestionMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SessionService {

    private final AgentSessionMapper sessionMapper;
    private final AiTaskMapper taskMapper;
    private final PersonMapper personMapper;
    private final ProjectMapper projectMapper;
    private final ProjectMemberMapper memberMapper;
    private final SessionTeamService teamService;
    private final AccessService access;
    private final GitWorkspaceService gitWorkspace;
    private final SessionAgentMapper sessionAgentMapper;
    private final TaskLogMapper taskLogMapper;
    private final TaskQuestionMapper taskQuestionMapper;
    private final TaskFileMapper taskFileMapper;
    private final TaskMemoryMapper taskMemoryMapper;
    private final TaskAgentRunMapper runMapper;

    /**
     * 当前查看者。用于过滤「别人的私有智能体」并按查看者的 Key 状态展示。
     * 后台线程（无登录上下文）下返回 null，此时只看平台内置智能体。
     */
    private Long viewerId() {
        try {
            return access.currentPersonId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    public Page<AgentSession> page(String keyword, long current, long size) {
        return page(keyword, current, size, null, false);
    }

    /** visibleIds 为 null 表示不限制（管理员）；includeClosed=true 时一并返回已关闭会话，便于回看历史 */
    public Page<AgentSession> page(String keyword, long current, long size, List<Long> visibleIds,
                                   boolean includeClosed) {
        LambdaQueryWrapper<AgentSession> q = new LambdaQueryWrapper<>();
        if (!includeClosed) q.eq(AgentSession::getStatus, "ACTIVE");
        if (visibleIds != null) {
            if (visibleIds.isEmpty()) return new Page<>(current, size);
            q.in(AgentSession::getProjectId, visibleIds);
        }
        q.orderByDesc(AgentSession::getId);
        Page<AgentSession> page = sessionMapper.selectPage(new Page<>(current, size), q);
        enrich(page.getRecords());
        return page;
    }

    public List<AgentSession> listByProject(Long projectId) {
        List<AgentSession> list = sessionMapper.selectList(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getProjectId, projectId)
                .eq(AgentSession::getStatus, "ACTIVE")
                .orderByAsc(AgentSession::getId));
        enrich(list);
        return list;
    }

    private void enrich(List<AgentSession> list) {
        for (AgentSession s : list) {
            Person p = personMapper.selectById(s.getPersonId());
            if (p != null) {
                s.setPersonName(p.getName());
                s.setPersonKind(p.getKind());
            }
            Project proj = projectMapper.selectById(s.getProjectId());
            if (proj != null) s.setProjectName(proj.getName());
            s.setRunningTasks(Math.toIntExact(taskMapper.selectCount(new LambdaQueryWrapper<com.xharness.entity.AiTask>()
                    .eq(com.xharness.entity.AiTask::getSessionId, s.getId())
                    .eq(com.xharness.entity.AiTask::getStatus, "RUNNING"))));
            s.setQueuedTasks(Math.toIntExact(taskMapper.selectCount(new LambdaQueryWrapper<com.xharness.entity.AiTask>()
                    .eq(com.xharness.entity.AiTask::getSessionId, s.getId())
                    .eq(com.xharness.entity.AiTask::getStatus, "QUEUED"))));
            s.setTeam(teamService.team(s, viewerId()));
            s.setTeamSize(s.getTeam() == null ? 0 : s.getTeam().size());
        }
    }

    /** 对话窗口左侧列表：会话 + 最后一条消息预览 + 任务数 */
    public List<AgentSession> chatList(String keyword, List<Long> visibleIds, Long projectId) {
        LambdaQueryWrapper<AgentSession> q = new LambdaQueryWrapper<>();
        q.eq(AgentSession::getStatus, "ACTIVE");
        if (projectId != null) {
            q.eq(AgentSession::getProjectId, projectId);
        } else if (visibleIds != null) {
            if (visibleIds.isEmpty()) return List.of();
            q.in(AgentSession::getProjectId, visibleIds);
        }
        q.orderByDesc(AgentSession::getUpdatedAt).orderByDesc(AgentSession::getId);
        List<AgentSession> list = sessionMapper.selectList(q);
        enrich(list);
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim().toLowerCase();
            list = list.stream().filter(s ->
                    (s.getProjectName() != null && s.getProjectName().toLowerCase().contains(k))
                            || (s.getPersonName() != null && s.getPersonName().toLowerCase().contains(k))
                            || (s.getBranchName() != null && s.getBranchName().toLowerCase().contains(k)))
                    .collect(Collectors.toList());
        }
        for (AgentSession s : list) {
            AiTask last = taskMapper.selectOne(new LambdaQueryWrapper<AiTask>()
                    .eq(AiTask::getSessionId, s.getId())
                    .orderByDesc(AiTask::getId)
                    .last("limit 1"));
            if (last != null) {
                s.setLastPrompt(last.getPrompt());
                s.setLastStatus(last.getStatus());
                s.setLastAt(last.getCreatedAt());
            }
            s.setTaskCount(Math.toIntExact(taskMapper.selectCount(new LambdaQueryWrapper<AiTask>()
                    .eq(AiTask::getSessionId, s.getId()))));
        }
        // 按最后一条消息时间倒序，让活跃对话排在最前
        list.sort((a, b) -> {
            java.time.LocalDateTime x = a.getLastAt();
            java.time.LocalDateTime y = b.getLastAt();
            if (x == null && y == null) return Long.compare(b.getId(), a.getId());
            if (x == null) return 1;
            if (y == null) return -1;
            return y.compareTo(x);
        });
        return list;
    }

    public AgentSession create(SessionCreateRequest req) {
        Person person = personMapper.selectById(req.getPersonId());
        if (person == null) throw new BizException("人员不存在");
        Project project = projectMapper.selectById(req.getProjectId());
        if (project == null) throw new BizException("项目不存在");
        // 人员必须是项目成员
        Long memberCount = memberMapper.selectCount(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, req.getProjectId())
                .eq(ProjectMember::getPersonId, req.getPersonId()));
        if (memberCount == null || memberCount == 0) throw new BizException("该人员不是项目成员，不能创建会话");
        // Agent 团队：优先用请求里的团队，其次虚拟员工默认绑定的 Agent
        Long agentId = req.getAgentId() != null ? req.getAgentId() : person.getAgentId();
        boolean hasTeam = req.getAgentIds() != null && !req.getAgentIds().isEmpty();
        if (agentId == null && !hasTeam) throw new BizException("未指定智能体");

        String branch = StringUtils.hasText(req.getBranchName())
                ? req.getBranchName().trim()
                : "agent/" + person.getId() + "/p" + project.getId();

        // 唯一维度：一人 × 一项目 × 一条个人分支（同一人可在该项目下按不同分支开多个会话）
        long exists = sessionMapper.selectCount(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getProjectId, req.getProjectId())
                .eq(AgentSession::getPersonId, req.getPersonId())
                .eq(AgentSession::getBranchName, branch)
                .eq(AgentSession::getStatus, "ACTIVE"));
        if (exists > 0) throw new BizException("该人员在此项目的分支 " + branch + " 已有会话，请换一个个人分支");

        // 历史关闭的同分支会话受唯一键约束：直接复活，避免重复创建失败
        AgentSession closed = sessionMapper.selectOne(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getProjectId, req.getProjectId())
                .eq(AgentSession::getPersonId, req.getPersonId())
                .eq(AgentSession::getBranchName, branch)
                .eq(AgentSession::getStatus, "CLOSED")
                .last("limit 1"));
        if (closed != null) {
            closed.setStatus("ACTIVE");
            closed.setAgentId(hasTeam ? req.getAgentIds().get(0) : agentId);
            closed.setBranchName(branch);
            sessionMapper.updateById(closed);
            teamService.setTeam(closed.getId(), toTeamRequests(req.getAgentIds(), agentId), viewerId());
            return getDetail(closed.getId());        }

        AgentSession s = new AgentSession();
        s.setProjectId(req.getProjectId());
        s.setPersonId(req.getPersonId());
        s.setAgentId(hasTeam ? req.getAgentIds().get(0) : agentId);
        s.setBranchName(branch);
        s.setStatus("ACTIVE");
        sessionMapper.insert(s);
        // 默认团队的可见性按会话主人判断（管理员/负责人代建会话时也能用该员工的私有智能体）
        teamService.initTeam(s.getId(), req.getAgentIds(), agentId, req.getPersonId());
        return getDetail(s.getId());
    }

    private List<com.xharness.dto.TeamAgentRequest> toTeamRequests(List<Long> agentIds, Long fallbackAgentId) {
        List<Long> ids = (agentIds == null || agentIds.isEmpty())
                ? (fallbackAgentId == null ? List.of() : List.of(fallbackAgentId))
                : agentIds;
        List<com.xharness.dto.TeamAgentRequest> list = new java.util.ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            com.xharness.dto.TeamAgentRequest r = new com.xharness.dto.TeamAgentRequest();
            r.setAgentId(ids.get(i));
            r.setOrd(i);
            r.setRole(i == 0 ? "LEAD" : "MEMBER");
            list.add(r);
        }
        return list;
    }

    public void close(Long id) {
        AgentSession s = sessionMapper.selectById(id);
        if (s == null) throw new BizException("会话不存在");
        long running = taskMapper.selectCount(new LambdaQueryWrapper<com.xharness.entity.AiTask>()
                .eq(com.xharness.entity.AiTask::getSessionId, id)
                .eq(com.xharness.entity.AiTask::getStatus, "RUNNING"));
        if (running > 0) throw new BizException("会话下仍有运行中的任务，不能关闭");
        // 排队中的任务一并取消，避免关闭后仍被调度执行
        taskMapper.update(null, new LambdaUpdateWrapper<com.xharness.entity.AiTask>()
                .eq(com.xharness.entity.AiTask::getSessionId, id)
                .eq(com.xharness.entity.AiTask::getStatus, "QUEUED")
                .set(com.xharness.entity.AiTask::getStatus, "CANCELLED")
                .set(com.xharness.entity.AiTask::getErrorMsg, "会话已关闭，任务已取消")
                .set(com.xharness.entity.AiTask::getFinishedAt, java.time.LocalDateTime.now()));
        s.setStatus("CLOSED");
        sessionMapper.updateById(s);
        // 会话关闭后清理 worktree（分支与已推送提交保留）
        try {
            Project p = projectMapper.selectById(s.getProjectId());
            if (p != null) gitWorkspace.removeWorktree(s, p);
        } catch (Exception e) {
            log.warn("清理会话 worktree 失败: {}", e.getMessage());
        }
    }

    /**
     * 删除会话及其对话记录（不可恢复）。
     * 仅清理平台侧数据：个人分支与已推送代码保留；任务沉淀的项目记忆属于项目知识，保留。
     */
    public void delete(Long id) {
        AgentSession s = sessionMapper.selectById(id);
        if (s == null) throw new BizException("会话不存在");
        Long me = viewerId();
        if (me != null && !me.equals(s.getPersonId()) && !access.isAdmin(me) && !access.isLeader(me)) {
            throw new BizException(403, "只能删除自己的会话");
        }
        // 执行中/排队中的任务先不允许删除，避免调度器写到已删除的数据上
        long active = taskMapper.selectCount(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getSessionId, id)
                .in(AiTask::getStatus, List.of("RUNNING", "QUEUED")));
        if (active > 0) throw new BizException("会话下仍有运行中或排队中的任务，请等待结束后再删除");

        List<Long> taskIds = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                        .eq(AiTask::getSessionId, id))
                .stream().map(AiTask::getId).collect(Collectors.toList());
        if (!taskIds.isEmpty()) {
            taskLogMapper.delete(new LambdaQueryWrapper<TaskLog>().in(TaskLog::getTaskId, taskIds));
            taskQuestionMapper.delete(new LambdaQueryWrapper<TaskQuestion>().in(TaskQuestion::getTaskId, taskIds));
            taskFileMapper.delete(new LambdaQueryWrapper<TaskFile>().in(TaskFile::getTaskId, taskIds));
            taskMemoryMapper.delete(new LambdaQueryWrapper<TaskMemory>().in(TaskMemory::getTaskId, taskIds));
            runMapper.delete(new LambdaQueryWrapper<TaskAgentRun>().in(TaskAgentRun::getTaskId, taskIds));
            taskMapper.delete(new LambdaQueryWrapper<AiTask>().in(AiTask::getId, taskIds));
        }
        sessionAgentMapper.delete(new LambdaQueryWrapper<SessionAgent>().eq(SessionAgent::getSessionId, id));
        // 清理 worktree（个人分支与已推送提交保留）
        try {
            Project p = projectMapper.selectById(s.getProjectId());
            if (p != null) gitWorkspace.removeWorktree(s, p);
        } catch (Exception e) {
            log.warn("清理会话 worktree 失败: {}", e.getMessage());
        }
        sessionMapper.deleteById(id);
    }

    public AgentSession get(Long id) {
        AgentSession s = sessionMapper.selectById(id);
        if (s == null) throw new BizException("会话不存在");
        return s;
    }

    /** 会话详情：带人员/项目名与智能体团队，供对话窗口头部展示 */
    public AgentSession getDetail(Long id) {
        AgentSession s = get(id);
        Person p = personMapper.selectById(s.getPersonId());
        if (p != null) {
            s.setPersonName(p.getName());
            s.setPersonKind(p.getKind());
        }
        Project proj = projectMapper.selectById(s.getProjectId());
        if (proj != null) s.setProjectName(proj.getName());
        s.setTeam(teamService.team(s, viewerId()));
        s.setTeamSize(s.getTeam().size());
        s.setRunningTasks(Math.toIntExact(taskMapper.selectCount(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getSessionId, s.getId()).eq(AiTask::getStatus, "RUNNING"))));
        s.setQueuedTasks(Math.toIntExact(taskMapper.selectCount(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getSessionId, s.getId()).eq(AiTask::getStatus, "QUEUED"))));
        return s;
    }
}
