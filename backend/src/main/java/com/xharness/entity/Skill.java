package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能（Skill）：一段可复用的工作方法论 / 能力说明。
 * key_name 同时是 ~/.orca/skills/&lt;key_name&gt;/SKILL.md 的目录名，启用后由 Orca 原生识别。
 */
@Data
public class Skill {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 英文标识，等同 skill 目录名 */
    private String keyName;
    private String name;
    private String nameEn;
    /** 需求 / 研发 / 审查 / 测试 / 通用 */
    private String category;
    private String description;
    /** 注入提示词的使用说明：何时用、怎么用 */
    private String usageHint;
    private String sourceRepo;
    private String sourcePath;
    private String sourceUrl;
    /** SKILL.md 原文 */
    private String content;
    private Integer builtin;
    private Integer status;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // ---- 视图字段（不入库） ----
    @TableField(exist = false)
    private List<Long> agentIds;
    @TableField(exist = false)
    private List<String> agentNames;
    @TableField(exist = false)
    private Integer agentCount;
}
