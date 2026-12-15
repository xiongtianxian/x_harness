package com.xharness.dto;

import lombok.Data;

/** 个人中心「我的模型」一行查询出的账户余额 */
@Data
public class ModelBalance {
    private Long modelId;
    /** 服务商是否提供余额查询接口 */
    private Boolean supported;
    /** 币种，如 CNY / USD；未知时为空 */
    private String currency;
    /** 可用余额（保留服务商原始精度，用字符串传输避免浮点误差） */
    private String amount;
    /** 给用户看的说明：成功/不支持/失败原因 */
    private String message;
}
