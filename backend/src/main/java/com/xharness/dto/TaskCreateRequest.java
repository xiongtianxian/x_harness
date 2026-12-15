package com.xharness.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class TaskCreateRequest {
    @NotNull(message = "会话不能为空")
    private Long sessionId;
    @NotBlank(message = "任务描述不能为空")
    private String prompt;
    /** 本条消息参战的智能体（有序，第一个为主控）；为空则用会话团队 */
    private List<Long> agentIds;
    /** SINGLE / TEAM，留空按智能体数量自动判定 */
    private String collabMode;
    /** 随消息发送的附件 id（先调 /files/upload 上传） */
    private List<Long> fileIds;
}
