package com.xharness.dto;

import lombok.Data;

/** 个人中心：账号 + GitLab 绑定 + 我的模型 Key 状态 */
@Data
public class ProfileView {
    private Long personId;
    private String name;
    private String username;
    /** REAL / VIRTUAL */
    private String kind;
    private Boolean admin;
    /** 是否项目负责人：可新建项目，并管理自己创建的项目 */
    private Boolean leader;

    /** GitLab 用户名 */
    private String gitlabUser;
    /** GitLab 个人访问令牌是否已配置（只回是否，不返回明文） */
    private Boolean gitlabTokenConfigured;

    /** 已配置 Key 的模型数 / 模型总数 */
    private Integer keyedModels;
    private Integer totalModels;
}
