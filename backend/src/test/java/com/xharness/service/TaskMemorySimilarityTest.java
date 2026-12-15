package com.xharness.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 任务相似度：用于「相同问题第二次提问」时复用上次结论 */
class TaskMemorySimilarityTest {

    @Test
    void identicalPromptScoresOne() {
        assertThat(TaskMemoryService.dice(
                TaskMemoryService.bigrams("给登录页加表单校验"),
                TaskMemoryService.bigrams("给登录页加表单校验"))).isEqualTo(1.0);
    }

    @Test
    void similarPromptScoresHigh() {
        double s = TaskMemoryService.dice(
                TaskMemoryService.bigrams("给登录页加表单校验"),
                TaskMemoryService.bigrams("登录页增加表单校验功能"));
        assertThat(s).isGreaterThan(0.5);
    }

    @Test
    void unrelatedPromptScoresLow() {
        double s = TaskMemoryService.dice(
                TaskMemoryService.bigrams("给登录页加表单校验"),
                TaskMemoryService.bigrams("部署数据库定时备份"));
        assertThat(s).isLessThan(0.2);
    }

    @Test
    void emptyInputIsSafe() {
        assertThat(TaskMemoryService.dice(
                TaskMemoryService.bigrams(null),
                TaskMemoryService.bigrams(""))).isZero();
    }
}
