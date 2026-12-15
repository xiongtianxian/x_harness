package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 项目需求契约：版本化，ACTIVE 为当前生效版本，是业务唯一真值 */
@Data
public class ProjectContract {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private String title;
    private String content;
    private Integer version;
    private Long prevContractId;
    /** ACTIVE / ARCHIVED */
    private String status;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
