package com.xharness.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次执行真正要用的模型：智能体绑定的模型没配 Key 时，自动回退到已配 Key 的默认模型。
 */
@Data
public class ModelExec {

    /** 实际使用的模型 id */
    private Long modelId;
    /** 实际使用的 provider/model */
    private String modelKey;
    /** 实际使用的模型名 */
    private String modelName;
    /** 注入执行进程的模型凭据环境变量 */
    private Map<String, String> env = new LinkedHashMap<>();
    /** 是否发生了回退 */
    private boolean fallback;
    /** 回退说明，写进任务日志 */
    private String fallbackNote;
}
