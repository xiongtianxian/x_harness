package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.Agent;
import com.xharness.entity.AgentSkill;
import com.xharness.entity.Skill;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.AgentSkillMapper;
import com.xharness.mapper.SkillMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能库：可复用的方法论包，按智能体粒度开关。
 * <p>
 * 三层落地：
 * 1) 库里存元数据 + SKILL.md 原文；
 * 2) 智能体启用后，执行时把「何时用、怎么用」注入该智能体的提示词（真正的粒度控制）；
 * 3) 同时把 SKILL.md 落到 ~/.orca/skills/&lt;key&gt;/SKILL.md，Orca 原生也能识别。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillService {

    private final SkillMapper skillMapper;
    private final AgentSkillMapper agentSkillMapper;
    private final AgentMapper agentMapper;
    private final HarnessProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile boolean seeded = false;

    @PostConstruct
    public void init() {
        try {
            seedBuiltin();
        } catch (Exception e) {
            log.warn("内置技能种子导入失败：{}", e.getMessage());
        }
    }

    public List<Skill> list() {
        List<Skill> list = skillMapper.selectList(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getStatus, 1)
                .orderByAsc(Skill::getId));
        fillAgents(list);
        // 列表页不需要全文，省带宽；详情接口再取
        list.forEach(s -> s.setContent(null));
        return list;
    }

    public Skill get(Long id) {
        Skill s = skillMapper.selectById(id);
        if (s == null) throw new BizException("技能不存在");
        fillAgents(List.of(s));
        return s;
    }

    /** 某智能体启用的技能（执行期使用，含 content） */
    public List<Skill> enabledOf(Long agentId) {
        if (agentId == null) return List.of();
        List<AgentSkill> rels = agentSkillMapper.selectList(new LambdaQueryWrapper<AgentSkill>()
                .eq(AgentSkill::getAgentId, agentId)
                .eq(AgentSkill::getEnabled, 1)
                .orderByAsc(AgentSkill::getOrd));
        List<Skill> result = new ArrayList<>();
        for (AgentSkill rel : rels) {
            Skill s = skillMapper.selectById(rel.getSkillId());
            if (s != null && s.getStatus() != null && s.getStatus() == 1) result.add(s);
        }
        return result;
    }

    /** 重建某智能体的技能绑定 */
    @Transactional
    public void setAgentSkills(Long agentId, List<Long> skillIds) {
        agentSkillMapper.delete(new LambdaQueryWrapper<AgentSkill>().eq(AgentSkill::getAgentId, agentId));
        if (skillIds == null) return;
        int ord = 0;
        for (Long sid : skillIds) {
            if (sid == null) continue;
            AgentSkill rel = new AgentSkill();
            rel.setAgentId(agentId);
            rel.setSkillId(sid);
            rel.setEnabled(1);
            rel.setOrd(ord++);
            agentSkillMapper.insert(rel);
        }
    }

    public Long create(Skill s) {
        if (!StringUtils.hasText(s.getKeyName())) throw new BizException("keyName 不能为空");
        s.setId(null);
        if (s.getStatus() == null) s.setStatus(1);
        if (s.getBuiltin() == null) s.setBuiltin(0);
        if (!StringUtils.hasText(s.getCategory())) s.setCategory("通用");
        skillMapper.insert(s);
        return s.getId();
    }

    public void update(Skill s) {
        Skill old = get(s.getId());
        if (old.getBuiltin() != null && old.getBuiltin() == 1) {
            // 内置技能只允许改说明与启用状态，避免误改坏种子内容
            Skill patch = new Skill();
            patch.setId(s.getId());
            patch.setDescription(s.getDescription());
            patch.setUsageHint(s.getUsageHint());
            patch.setStatus(s.getStatus());
            skillMapper.updateById(patch);
            return;
        }
        skillMapper.updateById(s);
    }

    public void delete(Long id) {
        Skill s = get(id);
        if (s.getBuiltin() != null && s.getBuiltin() == 1) throw new BizException("内置技能不可删除");
        skillMapper.deleteById(id);
        agentSkillMapper.delete(new LambdaQueryWrapper<AgentSkill>().eq(AgentSkill::getSkillId, id));
        // 同步清理 Orca 已落盘的 SKILL.md，避免删除后仍被执行器识别
        removeMaterialized(s.getKeyName());
    }

    /** 删除 ~/.orca/skills/{key}/SKILL.md；目录为空时一并删除 */
    private void removeMaterialized(String keyName) {
        if (!StringUtils.hasText(keyName)) return;
        try {
            Path dir = Paths.get(props.getSkillsDir()).resolve(keyName);
            Files.deleteIfExists(dir.resolve("SKILL.md"));
            if (Files.exists(dir)) {
                try (var list = Files.list(dir)) {
                    if (list.findAny().isEmpty()) Files.deleteIfExists(dir);
                }
            }
            log.info("已清理技能落盘文件: {}", keyName);
        } catch (Exception e) {
            log.warn("清理技能落盘文件失败 {}: {}", keyName, e.getMessage());
        }
    }

    /** 把技能落盘成 Orca 原生 skill（~/.orca/skills/<key>/SKILL.md），内容没变则跳过 */
    public List<String> materialize(List<Skill> skills) {
        List<String> written = new ArrayList<>();
        if (skills == null || skills.isEmpty()) return written;
        Path root = Paths.get(props.getSkillsDir());
        for (Skill s : skills) {
            if (!StringUtils.hasText(s.getContent())) continue;
            try {
                Path dir = root.resolve(s.getKeyName());
                Files.createDirectories(dir);
                Path file = dir.resolve("SKILL.md");
                String body = s.getContent();
                if (Files.exists(file) && body.equals(Files.readString(file, StandardCharsets.UTF_8))) continue;
                Files.writeString(file, body, StandardCharsets.UTF_8);
                written.add(s.getKeyName());
            } catch (Exception e) {
                log.warn("技能落盘失败 {}: {}", s.getKeyName(), e.getMessage());
            }
        }
        if (!written.isEmpty()) log.info("技能已同步到 Orca：{}", written);
        return written;
    }

    // ---------------- 内置种子 ----------------

    private void seedBuiltin() throws Exception {
        ClassPathResource res = new ClassPathResource("seed/skills.json");
        if (!res.exists()) return;
        JsonNode root;
        try (InputStream in = res.getInputStream()) {
            root = objectMapper.readTree(in);
        }
        JsonNode items = root.path("skills");
        if (!items.isArray()) return;
        Map<String, Long> agentIdByName = new HashMap<>();
        for (Agent a : agentMapper.selectList(new LambdaQueryWrapper<Agent>().eq(Agent::getStatus, 1))) {
            agentIdByName.put(a.getName(), a.getId());
        }
        for (JsonNode n : items) {
            String key = n.path("key").asText(null);
            if (!StringUtils.hasText(key)) continue;
            Skill exist = skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                    .eq(Skill::getKeyName, key).last("limit 1"));
            Skill s = exist != null ? exist : new Skill();
            s.setKeyName(key);
            s.setName(n.path("name").asText(key));
            s.setNameEn(n.path("nameEn").asText(key));
            s.setCategory(n.path("category").asText("通用"));
            s.setDescription(n.path("description").asText(""));
            s.setUsageHint(n.path("usageHint").asText(""));
            s.setSourceRepo(n.path("repo").asText(null));
            s.setSourcePath(n.path("path").asText(null));
            String repo = n.path("repo").asText("");
            String path = n.path("path").asText("");
            s.setSourceUrl(repo.isEmpty() ? null : "https://github.com/" + repo + (path.isEmpty() ? "" : "/tree/main/" + path));
            s.setContent(readSkillContent(key));
            s.setBuiltin(1);
            s.setStatus(1);
            if (exist == null) {
                skillMapper.insert(s);
            } else {
                skillMapper.updateById(s);
            }
            // 默认启用关系：仅在还没有任何绑定记录时写入，避免覆盖用户后来的调整
            Long count = agentSkillMapper.selectCount(new LambdaQueryWrapper<AgentSkill>()
                    .eq(AgentSkill::getSkillId, s.getId()));
            if (count == null || count == 0) {
                JsonNode agents = n.path("agents");
                if (agents.isArray()) {
                    int ord = 0;
                    for (JsonNode an : agents) {
                        Long aid = agentIdByName.get(an.asText());
                        if (aid == null) continue;
                        AgentSkill rel = new AgentSkill();
                        rel.setAgentId(aid);
                        rel.setSkillId(s.getId());
                        rel.setEnabled(1);
                        rel.setOrd(ord++);
                        agentSkillMapper.insert(rel);
                    }
                }
            }
        }
        seeded = true;
        log.info("内置技能种子就绪（{} 个）", items.size());
    }

    private String readSkillContent(String key) {
        try {
            ClassPathResource md = new ClassPathResource("seed/skills/" + key + "/SKILL.md");
            if (!md.exists()) return null;
            try (InputStream in = md.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            log.warn("读取技能原文失败 {}: {}", key, e.getMessage());
            return null;
        }
    }

    private void fillAgents(List<Skill> list) {
        if (list.isEmpty()) return;
        List<AgentSkill> rels = agentSkillMapper.selectList(new LambdaQueryWrapper<AgentSkill>()
                .eq(AgentSkill::getEnabled, 1));
        Map<Long, List<Long>> skillToAgents = new HashMap<>();
        for (AgentSkill rel : rels) {
            skillToAgents.computeIfAbsent(rel.getSkillId(), k -> new ArrayList<>()).add(rel.getAgentId());
        }
        Map<Long, String> agentNames = new HashMap<>();
        for (Agent a : agentMapper.selectList(new LambdaQueryWrapper<Agent>())) {
            agentNames.put(a.getId(), a.getName());
        }
        for (Skill s : list) {
            List<Long> ids = skillToAgents.getOrDefault(s.getId(), List.of());
            s.setAgentIds(ids);
            s.setAgentNames(ids.stream().map(id -> agentNames.getOrDefault(id, "#" + id)).toList());
            s.setAgentCount(ids.size());
        }
    }

    public boolean isSeeded() {
        return seeded;
    }
}
