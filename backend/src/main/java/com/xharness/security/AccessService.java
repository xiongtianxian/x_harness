package com.xharness.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.Person;
import com.xharness.entity.Project;
import com.xharness.entity.ProjectMember;
import com.xharness.mapper.PersonMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.mapper.ProjectMemberMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 统一访问控制：真实员工只能访问自己是成员的项目及其数据；管理员放行全部。
 */
@Service
@RequiredArgsConstructor
public class AccessService {

    private final PersonMapper personMapper;
    private final ProjectMemberMapper memberMapper;
    private final ProjectMapper projectMapper;
    private final HarnessProperties props;

    /** 当前登录人 personId */
    public Long currentPersonId() {
        Object principal = SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        if (principal instanceof Long) return (Long) principal;
        throw new BizException(401, "未登录");
    }

    /** 是否管理员 */
    public boolean isAdmin(Long personId) {
        Person p = personMapper.selectById(personId);
        return p != null && p.getUsername() != null && props.getAdminUsernames().contains(p.getUsername());
    }

    public boolean isAdmin() {
        return isAdmin(currentPersonId());
    }

    /** 是否项目负责人：可新建、编辑项目 */
    public boolean isLeader(Long personId) {
        Person p = personMapper.selectById(personId);
        return p != null && p.getLeader() != null && p.getLeader() == 1;
    }

    public boolean isLeader() {
        return isLeader(currentPersonId());
    }

    /** 项目管理者：管理员或负责人 */
    public boolean isProjectManager(Long personId) {
        return isAdmin(personId) || isLeader(personId);
    }

    public boolean isProjectManager() {
        return isProjectManager(currentPersonId());
    }

    /** 当前用户是否可访问项目（可见项目口径：成员 ∪ 自己创建） */
    public boolean canAccess(Long personId, Long projectId) {
        if (projectId == null) return false;
        if (isAdmin(personId)) return true;
        Long count = memberMapper.selectCount(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getPersonId, personId));
        if (count != null && count > 0) return true;
        if (isLeader(personId)) {
            Project p = projectMapper.selectById(projectId);
            return p != null && personId.equals(p.getOwnerId());
        }
        return false;
    }

    /** 要求可访问项目，否则抛 403 */
    public void requireProject(Long projectId) {
        if (!canAccess(currentPersonId(), projectId)) {
            throw new BizException(403, "无权访问该项目");
        }
    }

    /** 要求管理员，否则抛 403 */
    public void requireAdmin() {
        if (!isAdmin()) throw new BizException(403, "仅管理员可执行此操作");
    }

    /** 要求管理员或项目负责人，否则抛 403 */
    public void requireProjectManager() {
        if (!isProjectManager()) throw new BizException(403, "仅管理员或负责人可执行此操作");
    }

    /**
     * 当前用户可见的项目ID列表；管理员返回 null 表示不限制。
     * 统一口径：自己参与的项目 ∪ 自己创建的项目（负责人即使被移出成员，也仍能看到自己创建的项目）。
     */
    public List<Long> visibleProjectIds() {
        Long personId = currentPersonId();
        if (isAdmin(personId)) return null;
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        memberMapper.selectList(new LambdaQueryWrapper<ProjectMember>()
                        .eq(ProjectMember::getPersonId, personId))
                .forEach(m -> ids.add(m.getProjectId()));
        if (isLeader(personId)) {
            projectMapper.selectList(new LambdaQueryWrapper<Project>()
                            .eq(Project::getOwnerId, personId))
                    .forEach(p -> ids.add(p.getId()));
        }
        return new java.util.ArrayList<>(ids);
    }
}
