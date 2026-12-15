package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.dto.KeyTestResult;
import com.xharness.entity.Model;
import com.xharness.security.AccessService;
import com.xharness.service.ModelProbeService;
import com.xharness.service.ModelService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 模型管理：服务商 + 模型标识 + API Key。
 * <p>
 * 可见性：系统模型（owner 为空）全员可见；用户自己添加的模型仅本人可见。
 * 编辑权：内置/系统模型由管理员维护；个人模型只有本人可改删。
 */
@RestController
@RequestMapping("/models")
@RequiredArgsConstructor
public class ModelController {

    private final ModelService modelService;
    private final ModelProbeService probeService;
    private final AccessService access;

    @GetMapping
    public Result<List<Model>> list() {
        return Result.ok(modelService.listFor(access.currentPersonId()));
    }

    @GetMapping("/{id}")
    public Result<Model> get(@PathVariable Long id) {
        return Result.ok(modelService.get(id, access.currentPersonId()));
    }

    /** 新增模型：默认加为自己的私有模型；system=true 时加系统模型（仅管理员） */
    @PostMapping
    public Result<Void> create(@RequestBody Model m, @RequestParam(defaultValue = "false") boolean system) {
        modelService.create(m, access.currentPersonId(), system);
        return Result.ok();
    }

    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody Model m) {
        modelService.update(id, m, access.currentPersonId());
        return Result.ok();
    }

    /**
     * 连通性测试：用「当前登录人自己的」Key 做只读探测。
     * 平台不再保存共享 Key，所以谁的 Key 通不通由谁自己测。
     */
    @PostMapping("/{id}/test")
    public Result<KeyTestResult> test(@PathVariable Long id) {
        return Result.ok(probeService.test(id, access.currentPersonId()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        modelService.delete(id, access.currentPersonId());
        return Result.ok();
    }
}
