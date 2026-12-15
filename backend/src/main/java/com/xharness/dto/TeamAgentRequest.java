package com.xharness.dto;

import lombok.Data;

/** 会话团队成员入参 */
@Data
public class TeamAgentRequest {
    private Long agentId;
    /** LEAD / MEMBER，留空时第一个为 LEAD */
    private String role;
    /** 展示角色名，如 主控/执行/审查 */
    private String roleLabel;
    private Integer ord;
}
