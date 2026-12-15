package com.xharness.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 用量统计的一行：某人在某个模型上的消耗 */
@Data
public class UsageModelRow {
    private Long personId;
    private String personName;
    private String modelKey;
    private String modelName;
    private Long calls;
    private Long inputTokens;
    private Long outputTokens;
    private BigDecimal costUsd;
    private LocalDateTime lastUsedAt;

    public Long getTotalTokens() {
        return (inputTokens == null ? 0 : inputTokens) + (outputTokens == null ? 0 : outputTokens);
    }
}
