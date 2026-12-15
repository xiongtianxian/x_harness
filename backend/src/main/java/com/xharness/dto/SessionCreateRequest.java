package com.xharness.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class SessionCreateRequest {
    @NotNull(message = "项目不能为空")
    private Long projectId;
    @NotNull(message = "人员不能为空")
    private Long personId;
    private Long agentId;
    /** 会话智能体团队（有序，第一个为主控）；为空时回退到 agentId */
    private java.util.List<Long> agentIds;
    /** 个人分支名，留空则自动生成 agent/{personId}/p{projectId} */
    private String branchName;
}
