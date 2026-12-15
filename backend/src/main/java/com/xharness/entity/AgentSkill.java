package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 智能体 × 技能 的启用关系 */
@Data
public class AgentSkill {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long agentId;
    private Long skillId;
    private Integer enabled;
    private Integer ord;
    private LocalDateTime createdAt;
}
