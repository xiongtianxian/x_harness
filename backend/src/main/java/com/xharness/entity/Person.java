package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class Person {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    /** REAL / VIRTUAL */
    private String kind;
    private Long agentId;
    private String username;
    private String passwordHash;
    private String gitlabUser;
    private String gitlabTokenRef;
    private String accountRef;
    private Integer status;
    /** 1=项目负责人（可新建/编辑项目），0=普通成员 */
    private Integer leader;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableField(exist = false)
    private String agentName;
}
