package com.xharness.dto;

import lombok.Data;

@Data
public class LoginResponse {
    private String token;
    private Long personId;
    private String username;
    private String name;
    private String kind;
    private Boolean admin;
    /** 是否项目负责人：可新建、编辑项目 */
    private Boolean leader;
}
