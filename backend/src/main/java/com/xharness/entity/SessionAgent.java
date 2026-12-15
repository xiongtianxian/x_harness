package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 会话智能体团队成员：一个会话可挂多个智能体，按 ord 顺序协作 */
@Data
public class SessionAgent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sessionId;
    private Long agentId;
    /** LEAD 主控 / MEMBER 协作 */
    private String role;
    /** 展示用角色名：主控 / 执行 / 审查 */
    private String roleLabel;
    private Integer ord;
    private Integer enabled;
    private LocalDateTime createdAt;
}
