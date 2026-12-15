package com.xharness.dto;

import lombok.Data;

/**
 * 一次执行的 token 用量，由执行器回填。
 * <p>
 * 语义：null 表示「没采集到」（旧版本执行器或调用失败），0 表示「确实是 0」。
 * 统计时不要用 0 兜底去混淆这两者。
 * <p>
 * 归属说明：用量记在 task_agent_run 上，通过任务 → 会话 → 项目/人员这条链追溯到具体用户，
 * 与「用的是谁的 API Key」无关 —— 多人共用同一个 Key 时，平台侧仍能按人区分。
 */
@Data
public class TokenUsage {

    private Integer inputTokens;
    private Integer outputTokens;
    private Integer numTurns;
    private Double costUsd;
    /** 底层 Agent 的会话 ID，便于到执行侧溯源 */
    private String sessionId;

    public boolean isEmpty() {
        return inputTokens == null && outputTokens == null;
    }

    public int total() {
        return (inputTokens == null ? 0 : inputTokens) + (outputTokens == null ? 0 : outputTokens);
    }
}
