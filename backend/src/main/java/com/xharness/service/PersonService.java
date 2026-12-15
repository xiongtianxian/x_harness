package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.BizException;
import com.xharness.dto.TokenRequest;
import com.xharness.entity.Agent;
import com.xharness.entity.AgentSession;
import com.xharness.entity.Memory;
import com.xharness.entity.Model;
import com.xharness.entity.Person;
import com.xharness.entity.ProjectMember;
import com.xharness.entity.TaskMemory;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.AgentSessionMapper;
import com.xharness.mapper.MemoryMapper;
import com.xharness.mapper.ModelMapper;
import com.xharness.mapper.PersonMapper;
import com.xharness.mapper.ProjectMemberMapper;
import com.xharness.mapper.TaskMemoryMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
@RequiredArgsConstructor
public class PersonService {

    /** 重置密码后的初始密码 */
    public static final String DEFAULT_PASSWORD = "83754648";

    private final PersonMapper personMapper;
    private final AgentMapper agentMapper;
    private final ProjectMemberMapper memberMapper;
    private final AgentSessionMapper sessionMapper;
    private final ModelMapper modelMapper;
    private final MemoryMapper memoryMapper;
    private final TaskMemoryMapper taskMemoryMapper;
    private final PasswordEncoder passwordEncoder;
    private final KeystoreService keystoreService;

    public Page<Person> page(String kind, String keyword, long current, long size) {
        LambdaQueryWrapper<Person> q = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(kind)) {
            q.eq(Person::getKind, kind);
        }
        if (StringUtils.hasText(keyword)) {
            // 必须包一层 and，否则会变成 kind=? AND name LIKE ? OR username LIKE ?，把其他类型人员也查出来
            q.and(w -> w.like(Person::getName, keyword).or().like(Person::getUsername, keyword));
        }
        q.orderByDesc(Person::getId);
        Page<Person> page = personMapper.selectPage(new Page<>(current, size), q);
        page.getRecords().forEach(p -> {
            p.setPasswordHash(null);
            p.setGitlabTokenRef(mask(p.getGitlabTokenRef()));
            if (p.getAgentId() != null) {
                Agent a = agentMapper.selectById(p.getAgentId());
                if (a != null) p.setAgentName(a.getName());
            }
        });
        return page;
    }

    public List<Person> listByKind(String kind) {
        List<Person> list = personMapper.selectList(new LambdaQueryWrapper<Person>()
                .eq(StringUtils.hasText(kind), Person::getKind, kind)
                .eq(Person::getStatus, 1)
                .orderByAsc(Person::getId));
        list.forEach(p -> {
            p.setPasswordHash(null);
            p.setGitlabTokenRef(mask(p.getGitlabTokenRef()));
            if (p.getAgentId() != null) {
                Agent a = agentMapper.selectById(p.getAgentId());
                if (a != null) p.setAgentName(a.getName());
            }
        });
        return list;
    }

    public void create(Person p, String password) {
        if (!"REAL".equals(p.getKind()) && !"VIRTUAL".equals(p.getKind())) {
            throw new BizException("kind 必须是 REAL 或 VIRTUAL");
        }
        if ("REAL".equals(p.getKind())) {
            if (!StringUtils.hasText(p.getUsername())) throw new BizException("真实员工必须填 username");
            if (!StringUtils.hasText(password)) throw new BizException("真实员工必须设置密码");
            p.setPasswordHash(passwordEncoder.encode(password));
        }
        // 人员不再绑定智能体：用哪个 Agent 由使用者自己在会话/任务里决定
        p.setId(null);
        personMapper.insert(p);
    }

    public void update(Person p, String password, boolean clearAgentId) {
        Person old = personMapper.selectById(p.getId());
        if (old == null) throw new BizException("人员不存在");
        if ("REAL".equals(p.getKind()) && !StringUtils.hasText(p.getUsername())) {
            throw new BizException("真实员工必须填 username");
        }
        if (StringUtils.hasText(password)) {
            p.setPasswordHash(passwordEncoder.encode(password));
        } else {
            p.setPasswordHash(old.getPasswordHash());
        }
        personMapper.updateById(p);
        if (clearAgentId) {
            // updateById 会忽略 null 字段，解绑 Agent 需显式置空
            personMapper.update(null, new LambdaUpdateWrapper<Person>()
                    .eq(Person::getId, p.getId())
                    .set(Person::getAgentId, null));
        }
    }

    /** 重置为默认密码 */
    public void resetPassword(Long id) {
        Person p = personMapper.selectById(id);
        if (p == null) throw new BizException("人员不存在");
        if (!"REAL".equals(p.getKind())) throw new BizException("只有真实员工可重置密码");
        Person upd = new Person();
        upd.setId(id);
        upd.setPasswordHash(passwordEncoder.encode(DEFAULT_PASSWORD));
        personMapper.updateById(upd);
    }

    public void delete(Long id) {
        personMapper.deleteById(id);
        keystoreService.delete("person-gitlab-" + id);
        // 清理项目成员关系与该项目内会话（避免悬空引用）
        memberMapper.delete(new LambdaQueryWrapper<ProjectMember>().eq(ProjectMember::getPersonId, id));
        sessionMapper.update(null, new LambdaUpdateWrapper<AgentSession>()
                .eq(AgentSession::getPersonId, id)
                .eq(AgentSession::getStatus, "ACTIVE")
                .set(AgentSession::getStatus, "CLOSED"));
        // 清理该人员在各模型下的个人 Key
        List<Model> models = modelMapper.selectList(new LambdaQueryWrapper<Model>().select(Model::getId));
        for (Model m : models) {
            keystoreService.delete("person-" + id + "-model-" + m.getId());
        }
        // 个人记忆是账号私有数据，随账号一起软删；任务临时记忆直接物理清理
        memoryMapper.update(null, new LambdaUpdateWrapper<Memory>()
                .eq(Memory::getUserId, id)
                .eq(Memory::getMemoryType, "PERSONAL")
                .set(Memory::getIsDeleted, 1));
        taskMemoryMapper.delete(new LambdaQueryWrapper<TaskMemory>().eq(TaskMemory::getUserId, id));
    }

    /** 配置人员 GitLab token，明文入密钥库 */
    public void configToken(Long id, TokenRequest req) {
        Person p = personMapper.selectById(id);
        if (p == null) throw new BizException("人员不存在");
        String ref = "person-gitlab-" + id;
        keystoreService.put(ref, req.getGitlabToken());
        p.setGitlabTokenRef(ref);
        if (StringUtils.hasText(req.getGitlabUser())) {
            p.setGitlabUser(req.getGitlabUser());
        }
        personMapper.updateById(p);
    }

    public String getGitlabToken(Long personId) {
        Person p = personMapper.selectById(personId);
        return p == null ? null : keystoreService.get(p.getGitlabTokenRef());
    }

    /** 解除 GitLab 令牌绑定：删密钥库文件并清引用（用户名保留，方便重新绑定） */
    public void clearGitlabToken(Long personId) {
        Person p = personMapper.selectById(personId);
        if (p == null) throw new BizException("人员不存在");
        if (StringUtils.hasText(p.getGitlabTokenRef())) {
            keystoreService.delete(p.getGitlabTokenRef());
        }
        // updateById 会忽略 null 字段，清空必须走 UpdateWrapper 显式 set null
        personMapper.update(null, new LambdaUpdateWrapper<Person>()
                .eq(Person::getId, personId)
                .set(Person::getGitlabTokenRef, null));
    }

    /** 内部使用：不做脱敏 */
    public Person getRaw(Long personId) {
        Person p = personMapper.selectById(personId);
        if (p == null) throw new BizException("人员不存在");
        return p;
    }

    private String mask(String ref) {
        return StringUtils.hasText(ref) ? "******" : null;
    }
}
