package com.xharness.executor;

import com.xharness.dto.TokenUsage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CLI 输出 token 用量解析的单元测试。
 * 只覆盖纯解析逻辑，不启动 Spring 上下文。
 */
class CliUsageParserTest {

    @Test
    void parsesOpenAiStyleUsage() {
        TokenUsage usage = new TokenUsage();
        String text = "{\"usage\":{\"prompt_tokens\":123,\"completion_tokens\":45,\"total_tokens\":168}}";
        CliAgentExecutor.fillUsage(text, usage);
        assertEquals(123, usage.getInputTokens());
        assertEquals(45, usage.getOutputTokens());
        assertEquals(168, usage.total());
    }

    @Test
    void parsesAnthropicStyleUsage() {
        TokenUsage usage = new TokenUsage();
        String text = "{\"usage\":{\"input_tokens\":1000,\"output_tokens\":200}}";
        CliAgentExecutor.fillUsage(text, usage);
        assertEquals(1000, usage.getInputTokens());
        assertEquals(200, usage.getOutputTokens());
    }

    @Test
    void lastOccurrenceWinsForStreamingOutput() {
        TokenUsage usage = new TokenUsage();
        String text = "{\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}\n"
                + "{\"usage\":{\"input_tokens\":20,\"output_tokens\":2}}\n"
                + "{\"usage\":{\"input_tokens\":30,\"output_tokens\":3}}";
        CliAgentExecutor.fillUsage(text, usage);
        assertEquals(30, usage.getInputTokens());
        assertEquals(3, usage.getOutputTokens());
    }

    @Test
    void keepsUsageEmptyWhenOutputHasNoUsage() {
        TokenUsage usage = new TokenUsage();
        CliAgentExecutor.fillUsage("Agent 执行完成，没有输出用量信息", usage);
        assertNull(usage.getInputTokens());
        assertNull(usage.getOutputTokens());
        assertTrue(usage.isEmpty());
    }

    @Test
    void ignoresNullUsageOrBlankText() {
        // usage 由外部创建；这里只验证不抛异常
        CliAgentExecutor.fillUsage("{\"usage\":{\"input_tokens\":1}}", null);
        CliAgentExecutor.fillUsage(null, new TokenUsage());
        CliAgentExecutor.fillUsage("   ", new TokenUsage());
    }
}
