package com.xharness.service;

import com.xharness.config.HarnessProperties;
import com.xharness.entity.Skill;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 技能筛选：验证语义命中、topK 截断与三种注入模式 */
class SkillSelectorTest {

    private final SkillSelector selector = new SkillSelector();

    private Skill skill(long id, String key, String name, String category, String desc) {
        Skill s = new Skill();
        s.setId(id);
        s.setKeyName(key);
        s.setName(name);
        s.setNameEn(key);
        s.setCategory(category);
        s.setDescription(desc);
        s.setUsageHint(desc);
        return s;
    }

    private List<Skill> sampleSkills() {
        List<Skill> list = new ArrayList<>();
        list.add(skill(1, "frontend-design", "前端设计", "研发",
                "涉及页面、组件、样式与交互时使用，保证 Vue 前端实现与设计一致"));
        list.add(skill(2, "test-driven-development", "测试驱动开发", "测试",
                "实现新功能或修 bug 时先写测试，保证代码有验证依据"));
        list.add(skill(3, "code-review", "代码审查", "审查",
                "审查代码变更的正确性、安全与可维护性，产出审查报告"));
        list.add(skill(4, "writing-plans", "计划与任务拆解", "需求",
                "把需求拆成可验证的任务清单"));
        return list;
    }

    private HarnessProperties.Skills cfg(String mode, int topK) {
        HarnessProperties.Skills c = new HarnessProperties.Skills();
        c.setInjectMode(mode);
        c.setTopK(topK);
        return c;
    }

    @Test
    void smartModePicksRelevantSkill() {
        SkillSelector.Split split = selector.split(
                "给登录页加一个前端表单校验，样式要跟设计一致", sampleSkills(), cfg("smart", 2));
        assertThat(split.focused).isNotEmpty();
        assertThat(split.focused.get(0).getKeyName()).isEqualTo("frontend-design");
        assertThat(split.focused.size()).isLessThanOrEqualTo(2);
        assertThat(split.others).isNotEmpty();
    }

    @Test
    void smartModePicksReviewSkill() {
        SkillSelector.Split split = selector.split(
                "审查这次改动的安全风险，输出审查报告", sampleSkills(), cfg("smart", 1));
        assertThat(split.focused).hasSize(1);
        assertThat(split.focused.get(0).getKeyName()).isEqualTo("code-review");
    }

    @Test
    void topKIsRespected() {
        SkillSelector.Split split = selector.split(
                "实现前端页面，写测试，审查代码，再拆任务", sampleSkills(), cfg("smart", 2));
        assertThat(split.focused.size()).isEqualTo(2);
    }

    @Test
    void indexModePutsEverythingInOthers() {
        SkillSelector.Split split = selector.split("随便写点什么", sampleSkills(), cfg("index", 3));
        assertThat(split.focused).isEmpty();
        assertThat(split.others).hasSize(4);
    }

    @Test
    void allModeKeepsOldBehavior() {
        SkillSelector.Split split = selector.split("随便写点什么", sampleSkills(), cfg("all", 3));
        assertThat(split.focused).hasSize(4);
        assertThat(split.others).isEmpty();
    }

    @Test
    void emptySkillsAreSafe() {
        SkillSelector.Split split = selector.split("任意任务", List.of(), cfg("smart", 3));
        assertThat(split.focused).isEmpty();
        assertThat(split.others).isEmpty();
    }
}
