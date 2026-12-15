package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.entity.Skill;
import com.xharness.security.AccessService;
import com.xharness.service.AgentService;
import com.xharness.service.SkillService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 技能库：列表 / 详情 / 增删改 / 按智能体启停 */
@RestController
@RequestMapping("/skills")
@RequiredArgsConstructor
public class SkillController {

    private final SkillService skillService;
    private final AgentService agentService;
    private final AccessService access;

    @GetMapping("/list")
    public Result<List<Skill>> list() {
        return Result.ok(skillService.list());
    }

    @GetMapping("/{id}")
    public Result<Skill> get(@PathVariable Long id) {
        return Result.ok(skillService.get(id));
    }

    /** 某智能体启用的技能 */
    @GetMapping("/agent/{agentId}")
    public Result<List<Skill>> ofAgent(@PathVariable Long agentId) {
        return Result.ok(skillService.enabledOf(agentId));
    }

    /** 重建某智能体的技能绑定：只有该智能体可编辑人（内置→管理员，私有→本人）可以改 */
    @PutMapping("/agent/{agentId}")
    public Result<Void> setAgentSkills(@PathVariable Long agentId, @RequestBody Map<String, List<Long>> body) {
        agentService.requireEditable(agentId, access.currentPersonId());
        skillService.setAgentSkills(agentId, body.get("skillIds"));
        return Result.ok();
    }

    @PostMapping
    public Result<Long> create(@RequestBody Skill s) {
        access.requireProjectManager();
        return Result.ok(skillService.create(s));
    }

    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody Skill s) {
        access.requireProjectManager();
        Skill old = skillService.get(id);
        if (old.getBuiltin() != null && old.getBuiltin() == 1) {
            // 内置技能是平台资产，只有管理员可调整
            access.requireAdmin();
        }
        s.setId(id);
        skillService.update(s);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        access.requireProjectManager();
        skillService.delete(id);
        return Result.ok();
    }
}
