package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;

/** 模型：服务商 + 模型标识 + API Key 引用 */
@Data
public class Model {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String provider;
    /** provider/model，如 deepseek/deepseek-chat */
    private String modelKey;
    private String apiBase;
    /** API Key 的密钥库引用，不存明文 */
    private String apiKeyRef;
    private Integer builtin;
    /** 归属人；NULL=系统模型（全员可见），非 NULL=个人模型（仅本人可见） */
    private Long ownerId;
    private Integer status;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
