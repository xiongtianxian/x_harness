package com.xharness.dto;

import lombok.Data;

/** 个人中心里「我的模型 Key」一行 */
@Data
public class ProfileModelKey {
    private Long modelId;
    private String name;
    private String provider;
    private String modelKey;
    private String apiBase;
    /** 我是否为这个模型配置了 Key */
    private Boolean hasKey;
    /** Key 尾 4 位，便于确认配的是哪一把（不返回完整 Key） */
    private String keyHint;
}
