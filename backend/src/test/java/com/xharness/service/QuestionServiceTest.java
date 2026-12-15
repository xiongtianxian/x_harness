package com.xharness.service;

import com.xharness.config.HarnessProperties;
import com.xharness.entity.TaskQuestion;
import com.xharness.mapper.TaskQuestionMapper;
import com.xharness.monitor.SseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** ask_user 挂起/唤醒机制的纯逻辑测试：不依赖数据库与网络 */
class QuestionServiceTest {

    private QuestionService service;

    private QuestionService build(int timeoutSec) {
        HarnessProperties props = new HarnessProperties();
        props.getAsk().setEnabled(true);
        props.getAsk().setTimeoutSec(timeoutSec);
        TaskQuestionMapper mapper = mock(TaskQuestionMapper.class);
        AtomicLong seq = new AtomicLong(1);
        doAnswer(inv -> {
            ((TaskQuestion) inv.getArgument(0)).setId(seq.getAndIncrement());
            return 1;
        }).when(mapper).insert(any(TaskQuestion.class));
        SseService sse = mock(SseService.class);
        service = new QuestionService(mapper, sse, props);
        return service;
    }

    @AfterEach
    void tearDown() {
        if (service != null) service.shutdown();
    }

    @Test
    void answerWakesUpWaitingAgent() throws Exception {
        QuestionService svc = build(30);
        CompletableFuture<QuestionService.AskResult> future =
                svc.askAsync(2L, 28L, null, null, "用哪种方案？", List.of("方案A", "方案B"), 0);

        assertThat(future.isDone()).isFalse();
        assertThat(svc.answer(28L, 1L, 1, null)).isTrue();

        QuestionService.AskResult r = future.get(1, TimeUnit.SECONDS);
        assertThat(r.isAnswered()).isTrue();
        assertThat(r.getText()).contains("方案B");
    }

    @Test
    void freeTextAnswerIsPassedThrough() throws Exception {
        QuestionService svc = build(30);
        CompletableFuture<QuestionService.AskResult> future =
                svc.askAsync(2L, 29L, null, null, "怎么处理？", List.of("A", "B"), null);

        assertThat(svc.answer(29L, 1L, null, "先只改前端")).isTrue();
        QuestionService.AskResult r = future.get(1, TimeUnit.SECONDS);
        assertThat(r.getText()).contains("先只改前端");
    }

    @Test
    void timeoutReleasesModelToContinue() throws Exception {
        QuestionService svc = build(1);
        CompletableFuture<QuestionService.AskResult> future =
                svc.askAsync(2L, 30L, null, null, "选哪个？", List.of("A", "B"), null);

        QuestionService.AskResult r = future.get(5, TimeUnit.SECONDS);
        assertThat(r.isAnswered()).isFalse();
        assertThat(r.getText()).contains("未在");
        // 超时后再作答应失败
        assertThat(svc.answer(30L, 1L, 0, null)).isFalse();
    }

    @Test
    void cancelByTaskCompletesPendingFuture() throws Exception {
        QuestionService svc = build(30);
        CompletableFuture<QuestionService.AskResult> future =
                svc.askAsync(2L, 31L, null, null, "选哪个？", List.of("A", "B"), null);

        svc.cancelByTask(31L, "CANCELLED");

        QuestionService.AskResult r = future.get(1, TimeUnit.SECONDS);
        assertThat(r.isAnswered()).isFalse();
        assertThat(r.getText()).contains("CANCELLED");
    }

    @Test
    void secondQuestionOnSameTaskIsRejected() throws Exception {
        QuestionService svc = build(30);
        CompletableFuture<QuestionService.AskResult> first =
                svc.askAsync(2L, 32L, null, null, "第一个问题", List.of("A", "B"), null);
        CompletableFuture<QuestionService.AskResult> second =
                svc.askAsync(2L, 32L, null, null, "第二个问题", List.of("C", "D"), null);

        QuestionService.AskResult r2 = second.get(1, TimeUnit.SECONDS);
        assertThat(r2.getText()).contains("上一个问题尚未答复");

        svc.answer(32L, 1L, 0, null);
        assertThat(first.get(1, TimeUnit.SECONDS).isAnswered()).isTrue();
    }

    @Test
    void invalidOptionIndexIsRejected() throws Exception {
        QuestionService svc = build(30);
        CompletableFuture<QuestionService.AskResult> future =
                svc.askAsync(2L, 33L, null, null, "选哪个？", List.of("A", "B"), null);

        assertThat(svc.answer(33L, 1L, 5, null)).isFalse();
        svc.cancelByTask(33L, "清理");
        assertThat(future.isDone()).isTrue();
    }

    @Test
    void waitedMillisAccumulatesAfterAnswer() throws Exception {
        QuestionService svc = build(30);
        CompletableFuture<QuestionService.AskResult> future =
                svc.askAsync(2L, 34L, null, null, "选哪个？", List.of("A", "B"), null);
        Thread.sleep(120);
        svc.answer(34L, 1L, 0, null);
        future.get(1, TimeUnit.SECONDS);
        Thread.sleep(50);
        assertThat(svc.waitedMillis(34L)).isGreaterThanOrEqualTo(100L);
    }
}
