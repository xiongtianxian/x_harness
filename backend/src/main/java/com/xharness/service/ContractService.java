package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.BizException;
import com.xharness.entity.Project;
import com.xharness.entity.ProjectContract;
import com.xharness.entity.ProjectMember;
import com.xharness.mapper.ProjectContractMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.mapper.ProjectMemberMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 项目需求契约：结构化需求契约是业务唯一真值，记忆与文档只做辅助。
 * 每次发布生成新版本，旧版本归档保留。
 */
@Service
@RequiredArgsConstructor
public class ContractService {

    private final ProjectContractMapper contractMapper;
    private final ProjectMapper projectMapper;
    private final ProjectMemberMapper memberMapper;
    private final NotificationService notificationService;
    private final AccessService access;

    /** 当前生效契约 + 历史版本 */
    public Map<String, Object> view(Long projectId, Long viewerId) {
        access.requireProject(projectId);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("latest", latestRaw(projectId));
        r.put("versions", versions(projectId));
        return r;
    }

    public ProjectContract latestRaw(Long projectId) {
        return contractMapper.selectOne(new LambdaQueryWrapper<ProjectContract>()
                .eq(ProjectContract::getProjectId, projectId)
                .eq(ProjectContract::getStatus, "ACTIVE")
                .orderByDesc(ProjectContract::getVersion)
                .last("limit 1"));
    }

    public List<ProjectContract> versions(Long projectId) {
        return contractMapper.selectList(new LambdaQueryWrapper<ProjectContract>()
                .eq(ProjectContract::getProjectId, projectId)
                .orderByDesc(ProjectContract::getVersion));
    }

    public String latestContent(Long projectId) {
        ProjectContract c = latestRaw(projectId);
        return c == null ? null : c.getContent();
    }

    /** 发布新版本契约：仅管理员或项目负责人 */
    public ProjectContract publish(Long projectId, String title, String content, Long operatorId) {
        Project project = projectMapper.selectById(projectId);
        if (project == null) throw new BizException("项目不存在");
        if (!access.isAdmin(operatorId) && !operatorId.equals(project.getOwnerId())) {
            throw new BizException(403, "只有项目负责人或管理员可以维护需求契约");
        }
        if (!StringUtils.hasText(title) || !StringUtils.hasText(content)) {
            throw new BizException("契约标题与内容不能为空");
        }
        ProjectContract old = latestRaw(projectId);
        if (old != null) {
            old.setStatus("ARCHIVED");
            contractMapper.updateById(old);
        }
        ProjectContract c = new ProjectContract();
        c.setProjectId(projectId);
        c.setTitle(title.trim());
        c.setContent(content);
        c.setVersion(old == null ? 1 : (old.getVersion() == null ? 1 : old.getVersion()) + 1);
        c.setPrevContractId(old == null ? null : old.getId());
        c.setStatus("ACTIVE");
        c.setCreatedBy(operatorId);
        contractMapper.insert(c);
        notifyMembers(project, c, operatorId);
        return c;
    }

    /** 契约是业务唯一真值，发布新版本后主动通知项目成员，避免有人还按旧契约开发 */
    private void notifyMembers(Project project, ProjectContract c, Long operatorId) {
        Set<Long> ids = new LinkedHashSet<>();
        memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                        .eq(ProjectMember::getProjectId, project.getId()))
                .forEach(m -> ids.add(m.getPersonId()));
        if (project.getOwnerId() != null) ids.add(project.getOwnerId());
        ids.remove(operatorId);
        for (Long personId : ids) {
            notificationService.notify(personId, "CONTRACT_UPDATED",
                    "项目契约已更新 · " + project.getName(),
                    "v" + c.getVersion() + " " + c.getTitle(), "/projects");
        }
    }
}
