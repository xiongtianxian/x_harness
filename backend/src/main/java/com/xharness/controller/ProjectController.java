package com.xharness.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.BizException;
import com.xharness.common.Result;
import com.xharness.dto.DbConfigRequest;
import com.xharness.entity.Project;
import com.xharness.entity.ProjectMember;
import com.xharness.security.AccessService;
import com.xharness.service.ProjectService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/projects")
@RequiredArgsConstructor
public class ProjectController {

    private final ProjectService projectService;
    private final AccessService access;

    @GetMapping("/page")
    public Result<Page<Project>> page(@RequestParam(required = false) String keyword,
                                      @RequestParam(defaultValue = "1") long current,
                                      @RequestParam(defaultValue = "10") long size) {
        // 统一口径：管理员全部；其他人看「自己参与的项目 ∪ 自己创建的项目」
        return Result.ok(projectService.page(keyword, current, size, access.visibleProjectIds(), null));
    }

    @GetMapping("/list")
    public Result<List<Project>> list() {
        return Result.ok(projectService.listByIds(access.visibleProjectIds()));
    }

    @GetMapping("/mine")
    public Result<List<Project>> mine() {
        return Result.ok(projectService.listMyProjects(access.currentPersonId()));
    }

    @GetMapping("/{id}")
    public Result<Project> get(@PathVariable Long id) {
        access.requireProject(id);
        return Result.ok(projectService.get(id));
    }

    @PostMapping
    public Result<Void> create(@RequestBody Project project) {
        access.requireProjectManager();
        // 业务库配置只能由管理员通过 /db-config 维护
        if (!access.isAdmin()) {
            project.setDbUrl(null);
            project.setDbName(null);
            project.setDbUser(null);
            project.setDbCredRef(null);
            project.setDbMcpEnabled(0);
            project.setCredRef(null);
        }
        projectService.create(project, access.currentPersonId());
        return Result.ok();
    }

    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody Project project) {
        access.requireProjectManager();
        Project old = projectService.get(id);
        // 负责人只能编辑自己创建的项目；管理员不受限
        if (!access.isAdmin() && !Objects.equals(old.getOwnerId(), access.currentPersonId())) {
            throw new BizException(403, "只能编辑自己创建的项目");
        }
        // 业务库/凭据等敏感配置只能走管理员专属的 /db-config 接口，这里一律忽略
        if (!access.isAdmin()) {
            project.setDbUrl(null);
            project.setDbName(null);
            project.setDbUser(null);
            project.setDbCredRef(null);
            project.setDbMcpEnabled(null);
            project.setCredRef(null);
        }
        project.setId(id);
        projectService.update(project);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        access.requireAdmin();
        projectService.delete(id);
        return Result.ok();
    }

    @GetMapping("/{id}/members")
    public Result<List<ProjectMember>> members(@PathVariable Long id) {
        access.requireProject(id);
        return Result.ok(projectService.members(id));
    }

    @PostMapping("/{id}/members")
    public Result<Void> addMember(@PathVariable Long id, @RequestBody Map<String, String> body) {
        requireMemberManager(id);
        projectService.addMember(id, Long.valueOf(body.get("personId")), body.get("role"));
        return Result.ok();
    }

    @DeleteMapping("/{id}/members/{personId}")
    public Result<Void> removeMember(@PathVariable Long id, @PathVariable Long personId) {
        requireMemberManager(id);
        projectService.removeMember(id, personId);
        return Result.ok();
    }

    /** 成员管理：管理员，或该项目创建人（负责人） */
    private void requireMemberManager(Long projectId) {
        access.requireProjectManager();
        Project p = projectService.get(projectId);
        if (!access.isAdmin() && !Objects.equals(p.getOwnerId(), access.currentPersonId())) {
            throw new BizException(403, "只能管理自己创建的项目成员");
        }
    }

    @PutMapping("/{id}/db-config")
    public Result<Void> configDb(@PathVariable Long id, @RequestBody DbConfigRequest req) {
        access.requireAdmin();
        projectService.configDb(id, req);
        return Result.ok();
    }

    @PostMapping("/{id}/db-config/test")
    public Result<Map<String, Object>> testDb(@PathVariable Long id,
                                              @RequestBody(required = false) DbConfigRequest req) {
        access.requireAdmin();
        return Result.ok(projectService.testDbConnection(id, req));
    }
}
