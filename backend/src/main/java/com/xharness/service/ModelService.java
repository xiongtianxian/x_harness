package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.BizException;
import com.xharness.dto.ModelExec;
import com.xharness.dto.TokenRequest;
import com.xharness.entity.Agent;
import com.xharness.entity.Model;
import com.xharness.entity.Person;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.ModelMapper;
import com.xharness.mapper.PersonMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/** 模型注册与 API Key 管理 */
@Service
@RequiredArgsConstructor
public class ModelService {

    private final ModelMapper modelMapper;
    private final KeystoreService keystoreService;
    private final AccessService access;
    private final AgentMapper agentMapper;
    private final PersonMapper personMapper;

    /** 当前用户可见的模型：系统模型（owner 为空）+ 自己添加的模型 */
    public List<Model> listFor(Long personId) {
        List<Model> list = modelMapper.selectList(new LambdaQueryWrapper<Model>()
                .eq(Model::getStatus, 1)
                .and(w -> w.isNull(Model::getOwnerId).or().eq(Model::getOwnerId, personId))
                .orderByDesc(Model::getBuiltin)
                .orderByAsc(Model::getId));
        list.forEach(this::mask);
        return list;
    }

    public Model getRaw(Long id) {
        Model m = modelMapper.selectById(id);
        if (m == null) throw new BizException("模型不存在");
        return m;
    }

    /** 当前用户可见的模型：系统模型，或自己添加的模型 */
    public Model getVisible(Long id, Long personId) {
        Model m = getRaw(id);
        if (m.getOwnerId() != null && !m.getOwnerId().equals(personId)) {
            throw new BizException(403, "这是其他用户的私有模型，你无权访问");
        }
        return m;
    }

    public Model get(Long id, Long personId) {
        Model m = getVisible(id, personId);
        mask(m);
        return m;
    }

    /** 解析执行时使用的 provider/model 标识 */
    public String resolveModelKey(Long modelId) {
        if (modelId == null) return null;
        Model m = modelMapper.selectById(modelId);
        return m == null ? null : m.getModelKey();
    }

    /**
     * 新建模型：默认是自己的私有模型；system=true 时建系统模型（仅管理员）。
     */
    public void create(Model m, Long personId, boolean system) {
        m.setId(null);
        if (!StringUtils.hasText(m.getName())) throw new BizException("请填写模型显示名");
        if (!StringUtils.hasText(m.getModelKey())) {
            throw new BizException("modelKey 不能为空，格式 provider/model");
        }
        if (m.getStatus() == null) m.setStatus(1);
        m.setBuiltin(0);
        if (system) {
            if (!access.isAdmin(personId)) throw new BizException(403, "只有管理员可以添加系统模型");
            m.setOwnerId(null);
        } else {
            m.setOwnerId(personId);
        }
        modelMapper.insert(m);
    }

    public void update(Long id, Model m, Long personId) {
        Model old = getVisible(id, personId);
        m.setId(id);
        m.setBuiltin(old.getBuiltin());
        m.setOwnerId(old.getOwnerId());
        if (old.getBuiltin() != null && old.getBuiltin() == 1) {
            // 内置模型只允许管理员改 API Base / 启用状态
            if (!access.isAdmin(personId)) {
                throw new BizException(403, "内置模型仅管理员可修改，如需自定义请添加为自己的模型");
            }
            Model patch = new Model();
            patch.setId(id);
            patch.setApiBase(m.getApiBase());
            patch.setStatus(m.getStatus());
            modelMapper.updateById(patch);
            return;
        }
        if (old.getOwnerId() == null) {
            if (!access.isAdmin(personId)) {
                throw new BizException(403, "系统模型仅管理员可修改，如需自定义请添加为自己的模型");
            }
        }
        modelMapper.updateById(m);
    }

    // ==================== 个人级 Key（人 × 模型） ====================

    /**
     * 个人模型 Key 在密钥库中的引用名。
     * <p>
     * 约定：person-{personId}-model-{modelId}。不落 DB 列，
     * 存在性即「已配置」——同一个模型，每个用户各存一份，互不可见、互不覆盖。
     */
    public String personKeyRef(Long personId, Long modelId) {
        if (personId == null || modelId == null) return null;
        return "person-" + personId + "-model-" + modelId;
    }

    public String getPersonKey(Long personId, Long modelId) {
        return keystoreService.get(personKeyRef(personId, modelId));
    }

    public void putPersonKey(Long personId, Long modelId, String token) {
        if (personId == null || modelId == null) throw new BizException("参数不完整");
        if (!StringUtils.hasText(token)) throw new BizException("API Key 不能为空");
        getVisible(modelId, personId);
        keystoreService.put(personKeyRef(personId, modelId), token.trim());
    }

    public void deletePersonKey(Long personId, Long modelId) {
        keystoreService.delete(personKeyRef(personId, modelId));
    }

    /** 该用户是否给这个模型配过 Key */
    public boolean hasKey(Long modelId, Long personId) {
        if (modelId == null || personId == null) return false;
        return StringUtils.hasText(getPersonKey(personId, modelId));
    }

    /** 该用户已配 Key 的模型 id 集合 */
    public List<Long> keyedModelIds(Long personId) {
        if (personId == null) return List.of();
        return listFor(personId).stream().filter(m -> hasKey(m.getId(), personId)).map(Model::getId).toList();
    }

    /**
     * 解析执行时需要的模型环境变量（按服务商差异注入 API Key）。
     * Key 来自任务发起人自己的账号，平台不提供共享 Key。
     */
    public Map<String, String> envFor(Long modelId, Long personId) {
        Map<String, String> env = new LinkedHashMap<>();
        if (modelId == null) return env;
        Model m = modelMapper.selectById(modelId);
        if (m == null) return env;
        String key = getPersonKey(personId, modelId);
        if (!StringUtils.hasText(key)) return env;
        String envName = providerEnvName(m.getProvider());
        env.put(envName, key);
        env.put("HARNESS_MODEL_API_KEY", key);
        if (StringUtils.hasText(m.getApiBase())) {
            env.put(envEnvBaseName(m.getProvider()), m.getApiBase());
            if (envName.startsWith("OPENAI")) {
                env.put("OPENAI_API_BASE", m.getApiBase());
            }
        }
        if (envName.startsWith("OPENAI")) {
            env.put("OPENAI_API_KEY", key);
        }
        return env;
    }

    /**
     * 解析某次执行真正要用的模型：Key 一律取任务发起人自己的。
     * <p>
     * 规则（作用域严格限定在「这个人」）：
     * <ol>
     *   <li>智能体绑定的模型，本人配了 Key → 直接用；</li>
     *   <li>没配 → 回退到本人已配 Key 的另一个模型，并标注回退，避免少配一个 Key 整条协作链失败；</li>
     *   <li>本人一个 Key 都没配 → 返回空 env，由调用方明确报错（提示去个人中心配置）。</li>
     * </ol>
     * 绝不借用他人的 Key，也不再回退到平台共享 Key。
     */
    public ModelExec resolveExec(Long modelId, Long personId) {
        ModelExec exec = new ModelExec();
        Model want = modelId == null ? null : modelMapper.selectById(modelId);
        // 他人的私有模型对本用户不可见，按未绑定模型处理
        if (want != null && want.getOwnerId() != null && !want.getOwnerId().equals(personId)) {
            want = null;
        }

        if (want != null && hasKey(want.getId(), personId)) {
            fill(exec, want, personId, false, null);
            return exec;
        }

        Model fallbackModel = listFor(personId).stream()
                .filter(m -> hasKey(m.getId(), personId))
                .findFirst()
                .orElse(null);

        if (fallbackModel == null) {
            // 本人没有任何可用 Key：按原模型下发但 env 为空，调用方可据此给出清晰提示
            if (want != null) fill(exec, want, personId, false, null);
            exec.setFallbackNote("当前账号还没有配置任何模型 API Key，请到「个人中心」配置后再执行");
            return exec;
        }

        String note;
        if (want == null) {
            note = "智能体未绑定模型，使用你已配 Key 的模型 " + fallbackModel.getName();
        } else {
            note = "你尚未为 " + want.getName() + " 配置 API Key，本次回退到 " + fallbackModel.getName()
                    + "（建议到个人中心补齐 Key，以免影响产出质量）";
        }
        fill(exec, fallbackModel, personId, true, note);
        return exec;
    }

    private void fill(ModelExec exec, Model m, Long personId, boolean fallback, String note) {
        exec.setModelId(m.getId());
        exec.setModelKey(m.getModelKey());
        exec.setModelName(m.getName());
        exec.setEnv(envFor(m.getId(), personId));
        exec.setFallback(fallback);
        exec.setFallbackNote(note);
    }

    /** 该用户可用的默认模型名：第一个已配 Key 的模型；一个都没配时返回 null */
    public String defaultModelName(Long personId) {
        return listFor(personId).stream()
                .filter(m -> hasKey(m.getId(), personId))
                .map(Model::getName)
                .findFirst()
                .orElse(null);
    }

    /** 该用户已配 Key 的模型数量（前端提示用） */
    public long keyedModelCount(Long personId) {
        return listFor(personId).stream().filter(m -> hasKey(m.getId(), personId)).count();
    }

    /** 服务商 → API Key 环境变量名 */
    public String providerEnvName(String provider) {
        String p = provider == null ? "" : provider.toLowerCase(Locale.ROOT);
        if (p.contains("deepseek")) return "DEEPSEEK_API_KEY";
        if (p.contains("zhipu") || p.contains("glm") || p.contains("智谱") || p.contains("bigmodel")) return "ZHIPUAI_API_KEY";
        if (p.contains("moonshot") || p.contains("kimi")) return "MOONSHOT_API_KEY";
        if (p.contains("dashscope") || p.contains("qwen") || p.contains("阿里") || p.contains("百炼")) return "DASHSCOPE_API_KEY";
        if (p.contains("anthropic") || p.contains("claude")) return "ANTHROPIC_API_KEY";
        if (p.contains("openai")) return "OPENAI_API_KEY";
        return "OPENAI_API_KEY";
    }

    private String envEnvBaseName(String provider) {
        String key = providerEnvName(provider);
        return key.replace("_API_KEY", "_BASE_URL");
    }

    public void delete(Long id, Long personId) {
        Model m = getVisible(id, personId);
        if (m.getBuiltin() != null && m.getBuiltin() == 1) {
            throw new BizException("内置模型不可删除");
        }
        if (m.getOwnerId() == null && !access.isAdmin(personId)) {
            throw new BizException(403, "系统模型仅管理员可删除");
        }
        long bound = agentMapper.selectCount(new LambdaQueryWrapper<Agent>().eq(Agent::getModelId, id));
        if (bound > 0) {
            throw new BizException("仍有 " + bound + " 个智能体绑定该模型，请先解绑或改用其他模型后再删除");
        }
        modelMapper.deleteById(id);
        // 清理所有人针对该模型的个人 Key，避免密钥库残留
        List<Person> persons = personMapper.selectList(new LambdaQueryWrapper<Person>().select(Person::getId));
        for (Person p : persons) {
            keystoreService.delete("person-" + p.getId() + "-model-" + id);
        }
    }

    private void mask(Model m) {
        if (m == null) return;
        m.setApiKeyRef(StringUtils.hasText(m.getApiKeyRef()) ? "******" : null);
    }
}
