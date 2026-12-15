package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class Project {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String repoUrl;
    private String workDir;
    private String defaultBranch;
    private String docPath;
    private String credRef;
    private String dbUrl;
    private String dbName;
    private String dbUser;
    private String dbCredRef;
    private Integer dbMcpEnabled;
    private Integer status;
    /** 项目创建人；负责人只看/只改自己创建的项目 */
    private Long ownerId;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
