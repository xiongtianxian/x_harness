package com.xharness.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 用量统计的一行：某人的总消耗 + 按模型拆解 */
@Data
public class UsagePersonRow {
    private Long personId;
    private String personName;
    private Long calls;
    private Long inputTokens;
    private Long outputTokens;
    private BigDecimal costUsd;
    private List<UsageModelRow> models = new ArrayList<>();

    public Long getTotalTokens() {
        return (inputTokens == null ? 0 : inputTokens) + (outputTokens == null ? 0 : outputTokens);
    }
}
