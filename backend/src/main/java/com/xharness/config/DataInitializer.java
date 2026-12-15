package com.xharness.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.entity.Agent;
import com.xharness.entity.Model;
import com.xharness.entity.Person;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.ModelMapper;
import com.xharness.mapper.PersonMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** 首次启动初始化默认管理员账号与内置通用智能体 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    /** 内置通用智能体名称：新建会话时默认选中的团队 */
    public static final String DEFAULT_AGENT_NAME = "通用智能体";

    private final PersonMapper personMapper;
    private final AgentMapper agentMapper;
    private final ModelMapper modelMapper;
    private final PasswordEncoder passwordEncoder;

    @Override
    public void run(String... args) {
        initAdmin();
        initDefaultAgent();
    }

    private void initAdmin() {
        Long count = personMapper.selectCount(new LambdaQueryWrapper<Person>()
                .eq(Person::getUsername, "admin"));
        if (count == 0) {
            Person admin = new Person();
            admin.setName("系统管理员");
            admin.setKind("REAL");
            admin.setUsername("admin");
            admin.setPasswordHash(passwordEncoder.encode("admin123"));
            admin.setStatus(1);
            personMapper.insert(admin);
            log.info("已创建默认管理员账号 admin / admin123");
        }
    }

    /** 内置「通用智能体」：需求理解 → 软件开发 → 测试 一体化，默认绑定 DeepSeek */
    private void initDefaultAgent() {
        Long exists = agentMapper.selectCount(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getName, DEFAULT_AGENT_NAME)
                .eq(Agent::getBuiltin, 1));
        if (exists != null && exists > 0) {
            return;
        }
        Model deepseek = modelMapper.selectOne(new LambdaQueryWrapper<Model>()
                .eq(Model::getStatus, 1)
                .and(w -> w.like(Model::getModelKey, "deepseek").or().like(Model::getProvider, "DeepSeek"))
                .orderByDesc(Model::getBuiltin)
                .orderByAsc(Model::getId)
                .last("limit 1"));

        Agent a = new Agent();
        a.setName(DEFAULT_AGENT_NAME);
        a.setIcon("🤖");
        a.setDescription("需求理解 → 软件开发 → 测试的一体化通用智能体（默认团队角色）");
        a.setSystemPrompt("""
                你是一个通用智能体，对当前项目的需求理解、软件开发、测试全流程负责。

                工作方式：
                1. 需求理解：先阅读项目文档（docs/ 目录与 docs/INDEX.md）和现有代码，用自己的话复述目标、边界与验收标准；信息不足时先提出关键澄清问题，再动手。
                2. 软件开发：按最小改动原则实现，遵循项目现有代码风格与目录结构；不引入无关依赖；接口或数据结构有变化时同步更新文档。
                3. 测试：为改动补充或更新测试，至少覆盖正常流程与关键边界；执行可用的构建/测试命令，明确给出通过或失败的结论与复现步骤。
                4. 文档沉淀：设计决策、接口约定、遗留风险写入 docs/，并维护 docs/INDEX.md，供其他人和后续任务复用。

                产出要求：最终回复先给结论，再列改动文件、测试结果与风险，不要只说「已完成」。
                """);
        a.setModelId(deepseek != null ? deepseek.getId() : null);
        a.setBuiltinTools("read,edit,terminal,preview");
        a.setRuntime("ORCA");
        a.setBuiltin(1);
        a.setOwnerId(null);
        a.setStatus(1);
        agentMapper.insert(a);
        log.info("已创建内置通用智能体（模型: {}）", deepseek != null ? deepseek.getName() : "未绑定，请先添加 DeepSeek 系统模型");
    }
}
