package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.dto.KeyTestResult;
import com.xharness.dto.ModelBalance;
import com.xharness.dto.ProfileModelKey;
import com.xharness.dto.ProfileView;
import com.xharness.dto.TokenRequest;
import com.xharness.security.AccessService;
import com.xharness.service.ModelBalanceService;
import com.xharness.service.ModelProbeService;
import com.xharness.service.ProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 个人中心：配置自己的 GitLab 账号与自己每个模型的 API Key。
 * <p>
 * 所有接口都作用在「当前登录人」身上，不接受 personId 入参，从根上避免越权改别人的密钥。
 */
@RestController
@RequestMapping("/profile")
@RequiredArgsConstructor
public class ProfileController {

    private final ProfileService profileService;
    private final ModelProbeService probeService;
    private final ModelBalanceService balanceService;
    private final AccessService access;

    /** 账号概览：GitLab 绑定状态 + 已配 Key 的模型数 */
    @GetMapping
    public Result<ProfileView> info() {
        return Result.ok(profileService.info(access.currentPersonId()));
    }

    /** 我的模型 Key 列表（每个模型一行） */
    @GetMapping("/keys")
    public Result<List<ProfileModelKey>> keys() {
        return Result.ok(profileService.myKeys(access.currentPersonId()));
    }

    /** 保存我的某个模型 Key */
    @PutMapping("/keys/{modelId}")
    public Result<Void> saveKey(@PathVariable Long modelId, @RequestBody TokenRequest req) {
        profileService.saveModelKey(access.currentPersonId(), modelId, req.getToken());
        return Result.ok();
    }

    /** 删除我的某个模型 Key */
    @DeleteMapping("/keys/{modelId}")
    public Result<Void> deleteKey(@PathVariable Long modelId) {
        profileService.deleteModelKey(access.currentPersonId(), modelId);
        return Result.ok();
    }

    /** 用我自己的 Key 测试连通性 */
    @PostMapping("/keys/{modelId}/test")
    public Result<KeyTestResult> testKey(@PathVariable Long modelId) {
        return Result.ok(probeService.test(modelId, access.currentPersonId()));
    }

    /** 用我自己的 Key 查询该模型在服务商的账户余额 */
    @PostMapping("/keys/{modelId}/balance")
    public Result<ModelBalance> balance(@PathVariable Long modelId) {
        return Result.ok(balanceService.query(modelId, access.currentPersonId()));
    }

    /** 绑定 GitLab 账号：用户名 + 个人访问令牌 */
    @PutMapping("/gitlab")
    public Result<Void> saveGitlab(@RequestBody TokenRequest req) {
        profileService.saveGitlab(access.currentPersonId(), req);
        return Result.ok();
    }

    /** 解除 GitLab 令牌绑定 */
    @DeleteMapping("/gitlab")
    public Result<Void> clearGitlab() {
        profileService.clearGitlabToken(access.currentPersonId());
        return Result.ok();
    }
}
