package com.xharness.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.Result;
import com.xharness.dto.TokenRequest;
import com.xharness.entity.Person;
import com.xharness.security.AccessService;
import com.xharness.service.PersonService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/persons")
@RequiredArgsConstructor
public class PersonController {

    private final PersonService personService;
    private final AccessService access;

    @GetMapping("/page")
    public Result<Page<Person>> page(@RequestParam(required = false) String kind,
                                     @RequestParam(required = false) String keyword,
                                     @RequestParam(defaultValue = "1") long current,
                                     @RequestParam(defaultValue = "10") long size) {
        return Result.ok(personService.page(kind, keyword, current, size));
    }

    @GetMapping("/list")
    public Result<List<Person>> list(@RequestParam(required = false) String kind) {
        return Result.ok(personService.listByKind(kind));
    }

    @PostMapping
    public Result<Void> create(@RequestBody Map<String, String> body) {
        access.requireAdmin();
        Person p = new Person();
        p.setName(body.get("name"));
        p.setKind(body.get("kind"));
        p.setUsername(body.get("username"));
        String agentId = body.get("agentId");
        if (agentId != null && !agentId.isBlank()) p.setAgentId(Long.valueOf(agentId));
        p.setGitlabUser(body.get("gitlabUser"));
        p.setAccountRef(body.get("accountRef"));
        String leader = body.get("leader");
        if (leader != null && !leader.isBlank()) p.setLeader(Integer.valueOf(leader));
        personService.create(p, body.get("password"));
        return Result.ok();
    }

    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody Map<String, String> body) {
        access.requireAdmin();
        Person p = new Person();
        p.setId(id);
        p.setName(body.get("name"));
        p.setKind(body.get("kind"));
        p.setUsername(body.get("username"));
        String agentId = body.get("agentId");
        if (agentId != null && !agentId.isBlank()) p.setAgentId(Long.valueOf(agentId));
        p.setGitlabUser(body.get("gitlabUser"));
        p.setAccountRef(body.get("accountRef"));
        String leader = body.get("leader");
        if (leader != null && !leader.isBlank()) p.setLeader(Integer.valueOf(leader));
        String status = body.get("status");
        if (status != null) p.setStatus(Integer.valueOf(status));
        personService.update(p, body.get("password"), body.containsKey("agentId"));
        return Result.ok();
    }

    @PostMapping("/{id}/reset-password")
    public Result<Void> resetPassword(@PathVariable Long id) {
        access.requireAdmin();
        personService.resetPassword(id);
        return Result.ok();
    }

    @PostMapping("/{id}/token")
    public Result<Void> configToken(@PathVariable Long id, @RequestBody TokenRequest req) {
        access.requireAdmin();
        personService.configToken(id, req);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        access.requireAdmin();
        personService.delete(id);
        return Result.ok();
    }
}
