package com.xharness.dto;

import lombok.Data;

@Data
public class TokenRequest {
    /** GitLab 个人访问令牌 */
    private String gitlabToken;
    private String gitlabUser;
    /** 模型 API Key（写密钥库，DB 只存引用） */
    private String token;
}
