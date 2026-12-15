package com.xharness.service;

import com.xharness.common.BizException;
import com.xharness.dto.ProfileModelKey;
import com.xharness.dto.ProfileView;
import com.xharness.dto.TokenRequest;
import com.xharness.entity.Model;
import com.xharness.entity.Person;
import com.xharness.mapper.PersonMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 个人中心：账号信息、GitLab 绑定、以及「我的模型 Key」。
 * <p>
 * 两条硬规则：
 * <ol>
 *   <li>模型 Key 是「人 × 模型」的，只能改自己的——接口不接受 personId 入参，一律取登录人；</li>
 *   <li>平台不再保存共享 Key，包括管理员在内，每个人都要自己配。</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class ProfileService {

    private final PersonMapper personMapper;
    private final PersonService personService;
    private final ModelService modelService;
    private final AccessService access;
    private final GitLabProbeService gitlabProbeService;

    public ProfileView info(Long personId) {
        Person p = personMapper.selectById(personId);
        if (p == null) throw new BizException("账号不存在");
        ProfileView v = new ProfileView();
        v.setPersonId(p.getId());
        v.setName(p.getName());
        v.setUsername(p.getUsername());
        v.setKind(p.getKind());
        v.setAdmin(access.isAdmin(personId));
        v.setLeader(access.isLeader(personId));
        v.setGitlabUser(p.getGitlabUser());
        v.setGitlabTokenConfigured(StringUtils.hasText(personService.getGitlabToken(personId)));
        List<Model> models = modelService.listFor(personId);
        v.setTotalModels(models.size());
        v.setKeyedModels((int) models.stream().filter(m -> modelService.hasKey(m.getId(), personId)).count());
        return v;
    }

    /** 我的模型 Key 列表：每个模型一行，标明我是否已配 */
    public List<ProfileModelKey> myKeys(Long personId) {
        List<ProfileModelKey> rows = new ArrayList<>();
        for (Model m : modelService.listFor(personId)) {
            ProfileModelKey row = new ProfileModelKey();
            row.setModelId(m.getId());
            row.setName(m.getName());
            row.setProvider(m.getProvider());
            row.setModelKey(m.getModelKey());
            row.setApiBase(m.getApiBase());
            String key = modelService.getPersonKey(personId, m.getId());
            boolean has = StringUtils.hasText(key);
            row.setHasKey(has);
            row.setKeyHint(has ? maskTail(key) : null);
            rows.add(row);
        }
        return rows;
    }

    /** 保存我的模型 Key（覆盖写） */
    public void saveModelKey(Long personId, Long modelId, String token) {
        modelService.putPersonKey(personId, modelId, token);
    }

    public void deleteModelKey(Long personId, Long modelId) {
        modelService.deletePersonKey(personId, modelId);
    }

    /** 保存 GitLab 绑定：用户名可选填，token 为空表示只改用户名；带 token 时先做连通性检测 */
    public void saveGitlab(Long personId, TokenRequest req) {
        Person p = personMapper.selectById(personId);
        if (p == null) throw new BizException("账号不存在");
        if (!StringUtils.hasText(req.getGitlabToken())) {
            if (!StringUtils.hasText(req.getGitlabUser())) {
                throw new BizException("请填写 GitLab 用户名或访问令牌");
            }
            // 只更新用户名，token 保持不变
            Person patch = new Person();
            patch.setId(personId);
            patch.setGitlabUser(req.getGitlabUser().trim());
            personMapper.updateById(patch);
            return;
        }
        // 先验证 token 能连通 GitLab，不通直接阻止保存
        gitlabProbeService.verify(req.getGitlabToken().trim(), req.getGitlabUser());
        personService.configToken(personId, req);
    }

    /** 解除 GitLab 绑定（保留用户名，清掉 token） */
    public void clearGitlabToken(Long personId) {
        Person p = personMapper.selectById(personId);
        if (p == null) throw new BizException("账号不存在");
        personService.clearGitlabToken(personId);
    }

    /** 只回尾 4 位，避免前端把 Key 拿去做别的事 */
    private String maskTail(String key) {
        String k = key.trim();
        return k.length() <= 4 ? "****" : "****" + k.substring(k.length() - 4);
    }
}
