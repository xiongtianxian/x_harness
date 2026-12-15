package com.xharness.dto;

import lombok.Data;

/** 模型 API Key 连通性测试结果 */
@Data
public class KeyTestResult {

    private Long modelId;
    private String modelName;
    private boolean ok;
    /** 耗时（毫秒），含建连与响应 */
    private long latencyMs;
    /** 实际探测的端点，便于排查 */
    private String endpoint;
    /** 结论：成功时是补充信息（如走的是哪条接口），失败时是原因 */
    private String message;
    /** 探测 /models 时目标模型是否在返回列表里；没走这条接口则为 null */
    private Boolean targetFound;
}
