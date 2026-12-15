package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.dto.DbConfigRequest;
import com.xharness.entity.AgentSession;
import com.xharness.entity.AiTask;
import com.xharness.entity.Memory;
import com.xharness.entity.Person;
import com.xharness.entity.Project;
import com.xharness.entity.ProjectContract;
import com.xharness.entity.ProjectMember;
import com.xharness.entity.SessionAgent;
import com.xharness.entity.TaskMemory;
import com.xharness.mapper.AgentSessionMapper;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.MemoryMapper;
import com.xharness.mapper.PersonMapper;
import com.xharness.mapper.ProjectContractMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.mapper.ProjectMemberMapper;
import com.xharness.mapper.SessionAgentMapper;
import com.xharness.mapper.TaskMemoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectService {

    private final ProjectMapper projectMapper;
    private final ProjectMemberMapper memberMapper;
    private final PersonMapper personMapper;
    private final KeystoreService keystoreService;
    private final HarnessProperties props;
    private final AgentSessionMapper sessionMapper;
    private final SessionAgentMapper sessionAgentMapper;
    private final AiTaskMapper taskMapper;
    private final ProjectContractMapper contractMapper;
    private final MemoryMapper memoryMapper;
    private final TaskMemoryMapper taskMemoryMapper;

    /**
     * visibleIds 为 null 表示不限制项目范围；ownerId 非 null 时只查该人创建的项目。
     */
    public Page<Project> page(String keyword, long current, long size, List<Long> visibleIds, Long ownerId) {
        LambdaQueryWrapper<Project> q = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) q.like(Project::getName, keyword);
        if (ownerId != null) q.eq(Project::getOwnerId, ownerId);
        if (visibleIds != null) {
            if (visibleIds.isEmpty()) return new Page<>(current, size);
            q.in(Project::getId, visibleIds);
        }
        q.orderByDesc(Project::getId);
        Page<Project> page = projectMapper.selectPage(new Page<>(current, size), q);
        page.getRecords().forEach(this::mask);
        return page;
    }

    public List<Project> listAll() {
        List<Project> list = projectMapper.selectList(new LambdaQueryWrapper<Project>()
                .eq(Project::getStatus, 1).orderByAsc(Project::getId));
        list.forEach(this::mask);
        return list;
    }

    /** 按可见项目 id 列表查询；null 表示不限制（管理员） */
    public List<Project> listByIds(List<Long> ids) {
        if (ids == null) return listAll();
        if (ids.isEmpty()) return List.of();
        List<Project> list = projectMapper.selectList(new LambdaQueryWrapper<Project>()
                .eq(Project::getStatus, 1)
                .in(Project::getId, ids)
                .orderByAsc(Project::getId));
        list.forEach(this::mask);
        return list;
    }

    /** 当前用户可见的项目(仅其参与的项目) */
    public List<Project> listMyProjects(Long personId) {
        List<Long> ids = memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                        .eq(ProjectMember::getPersonId, personId))
                .stream().map(ProjectMember::getProjectId).toList();
        if (ids.isEmpty()) return List.of();
        List<Project> list = projectMapper.selectBatchIds(ids);
        list.forEach(this::mask);
        return list;
    }

    public Project get(Long id) {
        Project p = projectMapper.selectById(id);
        if (p == null) throw new BizException("项目不存在");
        mask(p);
        return p;
    }

    private void mask(Project p) {
        if (StringUtils.hasText(p.getDbCredRef())) p.setDbCredRef("******");
        if (StringUtils.hasText(p.getCredRef())) p.setCredRef("******");
    }

    public void create(Project p, Long creatorId) {
        if (!StringUtils.hasText(p.getRepoUrl())) throw new BizException("项目地址不能为空");
        if (!StringUtils.hasText(p.getName())) throw new BizException("项目名不能为空");
        p.setName(p.getName().trim());
        requireNameUnique(p.getName(), null);
        // 工作目录 = workspace-root + 项目名；文档目录由系统配置统一约定，均不从前端录入
        p.setWorkDir(GitWorkspaceService.workDirOf(props.getWorkspaceRoot(), p.getName()));
        p.setDocPath(normalizeDocDir(props.getDocDir()));
        if (!StringUtils.hasText(p.getDefaultBranch())) p.setDefaultBranch("main");
        if (p.getDbMcpEnabled() == null) p.setDbMcpEnabled(0);
        p.setId(null);
        p.setOwnerId(creatorId);
        projectMapper.insert(p);
        // 创建人自动成为项目成员，保证新建后能立刻在会话/任务里选到该项目
        if (creatorId != null) {
            ProjectMember m = new ProjectMember();
            m.setProjectId(p.getId());
            m.setPersonId(creatorId);
            m.setRole("OWNER");
            memberMapper.insert(m);
        }
    }

    /** 项目名同时是中心机工作目录名，重名会导致两个项目共用同一份 clone/worktree */
    private void requireNameUnique(String name, Long excludeId) {
        LambdaQueryWrapper<Project> q = new LambdaQueryWrapper<Project>().eq(Project::getName, name);
        if (excludeId != null) q.ne(Project::getId, excludeId);
        Long count = projectMapper.selectCount(q);
        if (count != null && count > 0) {
            throw new BizException("项目名「" + name + "」已存在：工作目录按项目名生成，重名会让代码目录互相覆盖");
        }
    }

    public void update(Project p) {
        Project old = projectMapper.selectById(p.getId());
        if (old == null) throw new BizException("项目不存在");
        if (StringUtils.hasText(p.getName())) {
            p.setName(p.getName().trim());
            requireNameUnique(p.getName(), p.getId());
        }
        // 敏感字段为脱敏占位时保留原值；创建人不允许被改写
        if ("******".equals(p.getDbCredRef())) p.setDbCredRef(old.getDbCredRef());
        if ("******".equals(p.getCredRef())) p.setCredRef(old.getCredRef());
        p.setOwnerId(old.getOwnerId());
        // 改名时工作目录跟着项目名走；文档目录始终跟随系统配置
        p.setWorkDir(GitWorkspaceService.workDirOf(props.getWorkspaceRoot(),
                StringUtils.hasText(p.getName()) ? p.getName() : old.getName()));
        p.setDocPath(normalizeDocDir(props.getDocDir()));
        projectMapper.updateById(p);
    }

    /** 文档目录统一成 `xxx/` 形式 */
    private String normalizeDocDir(String dir) {
        String d = StringUtils.hasText(dir) ? dir.trim() : "docs/";
        while (d.startsWith("/")) d = d.substring(1);
        return d.endsWith("/") ? d : d + "/";
    }

    public void delete(Long id) {
        Project p = projectMapper.selectById(id);
        if (p == null) return;
        long running = taskMapper.selectCount(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getProjectId, id).eq(AiTask::getStatus, "RUNNING"));
        if (running > 0) throw new BizException("项目下仍有运行中的任务，暂不能删除");
        // 1) 取消排队任务（保留历史记录）
        taskMapper.update(null, new LambdaUpdateWrapper<AiTask>()
                .eq(AiTask::getProjectId, id).eq(AiTask::getStatus, "QUEUED")
                .set(AiTask::getStatus, "CANCELLED")
                .set(AiTask::getErrorMsg, "项目已删除，任务已取消")
                .set(AiTask::getFinishedAt, java.time.LocalDateTime.now()));
        // 2) 清理会话与团队关系
        List<AgentSession> sessions = sessionMapper.selectList(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getProjectId, id));
        for (AgentSession s : sessions) {
            sessionAgentMapper.delete(new LambdaQueryWrapper<SessionAgent>().eq(SessionAgent::getSessionId, s.getId()));
        }
        sessionMapper.delete(new LambdaQueryWrapper<AgentSession>().eq(AgentSession::getProjectId, id));
        memberMapper.delete(new LambdaQueryWrapper<ProjectMember>().eq(ProjectMember::getProjectId, id));
        // 3) 清理项目级契约、记忆与任务临时记忆，避免留下孤儿数据
        contractMapper.delete(new LambdaQueryWrapper<ProjectContract>()
                .eq(ProjectContract::getProjectId, id));
        memoryMapper.update(null, new LambdaUpdateWrapper<Memory>()
                .eq(Memory::getProjectId, id)
                .set(Memory::getIsDeleted, 1));
        taskMemoryMapper.delete(new LambdaQueryWrapper<TaskMemory>()
                .eq(TaskMemory::getProjectId, id));
        projectMapper.deleteById(id);
        // 4) 清理中心机上的 clone 与 worktree 目录
        deleteWorkDir(p);
    }

    /** 删除项目工作目录（{workspace-root}/{项目名}） */
    private void deleteWorkDir(Project p) {
        try {
            java.nio.file.Path dir = java.nio.file.Paths.get(GitWorkspaceService.workDirOf(props.getWorkspaceRoot(), p.getName()));
            if (!java.nio.file.Files.exists(dir)) return;
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        java.nio.file.Files.deleteIfExists(path);
                    } catch (Exception ignored) { }
                });
            }
        } catch (Exception e) {
            log.warn("清理项目目录失败 {}: {}", p.getName(), e.getMessage());
        }
    }

    /** 配置业务库，密码写密钥库 */
    public void configDb(Long id, DbConfigRequest req) {
        Project p = projectMapper.selectById(id);
        if (p == null) throw new BizException("项目不存在");
        p.setDbUrl(req.getDbUrl());
        p.setDbName(req.getDbName());
        p.setDbUser(req.getDbUser());
        if (req.getDbMcpEnabled() != null) p.setDbMcpEnabled(req.getDbMcpEnabled());
        if (StringUtils.hasText(req.getDbPassword())) {
            String ref = "project-db-" + id;
            keystoreService.put(ref, req.getDbPassword());
            p.setDbCredRef(ref);
        }
        projectMapper.updateById(p);
    }

    public String getDbPassword(Long projectId) {
        Project p = projectMapper.selectById(projectId);
        return p == null ? null : keystoreService.get(p.getDbCredRef());
    }

    /** 便捷重载：只用 DB 中已保存的值测试 */
    public java.util.Map<String, Object> testDbConnection(Long projectId) {
        return testDbConnection(projectId, null);
    }

    /** 测试业务库连接：优先用前端表单传的值，没有则回退数据库里已保存的值 */
    public java.util.Map<String, Object> testDbConnection(Long projectId, com.xharness.dto.DbConfigRequest req) {
        Project p = projectMapper.selectById(projectId);
        if (p == null) throw new BizException("项目不存在");

        String dbUrl = (req != null && org.springframework.util.StringUtils.hasText(req.getDbUrl()))
                ? req.getDbUrl() : p.getDbUrl();
        String dbUser = (req != null && org.springframework.util.StringUtils.hasText(req.getDbUser()))
                ? req.getDbUser() : p.getDbUser();
        String password;
        if (req != null && org.springframework.util.StringUtils.hasText(req.getDbPassword())) {
            password = req.getDbPassword();
        } else {
            password = keystoreService.get(p.getDbCredRef());
        }

        if (!org.springframework.util.StringUtils.hasText(dbUrl)) {
            java.util.Map<String, Object> r = new java.util.HashMap<>();
            r.put("success", false);
            r.put("error", "未配置业务库地址");
            return r;
        }

        java.util.Map<String, Object> result = new java.util.HashMap<>();
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection(
                dbUrl, dbUser, password == null ? "" : password)) {
            try (java.sql.Statement st = conn.createStatement();
                 java.sql.ResultSet rs = st.executeQuery("SELECT VERSION()")) {
                result.put("success", true);
                if (rs.next()) result.put("version", rs.getString(1));
            }
        } catch (Exception e) {
            result.put("success", false);
            result.put("error", e.getMessage());
        }
        return result;
    }

    /** 项目成员管理 */
    public List<ProjectMember> members(Long projectId) {
        return memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId));
    }

    public void addMember(Long projectId, Long personId, String role) {
        Person person = personMapper.selectById(personId);
        if (person == null) throw new BizException("人员不存在");
        long exists = memberMapper.selectCount(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getPersonId, personId));
        if (exists > 0) throw new BizException("该人员已在项目中");
        ProjectMember m = new ProjectMember();
        m.setProjectId(projectId);
        m.setPersonId(personId);
        m.setRole(StringUtils.hasText(role) ? role : "DEVELOPER");
        memberMapper.insert(m);
    }

    public void removeMember(Long projectId, Long personId) {
        memberMapper.delete(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getPersonId, personId));
    }
}
