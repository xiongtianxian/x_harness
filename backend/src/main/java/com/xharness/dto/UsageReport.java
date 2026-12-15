package com.xharness.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 用量报表：一次查询的完整结果，前端口径统一（我的 / 全平台都复用这个结构） */
@Data
public class UsageReport {

    /** me / all */
    private String scope;
    private LocalDateTime from;
    private LocalDateTime to;
    private Summary summary = new Summary();
    private List<UsagePersonRow> rows = new ArrayList<>();
    /** 库里还有多少阶段没采到用量（历史任务），提示用 */
    private Long uncollected;

    @Data
    public static class Summary {
        private Long calls;
        private Long inputTokens;
        private Long outputTokens;
        private Long totalTokens;
        private BigDecimal costUsd;
        private Integer persons;
        private Integer models;
    }
}
