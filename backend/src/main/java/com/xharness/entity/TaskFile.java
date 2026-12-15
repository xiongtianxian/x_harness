package com.xharness.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 聊天附件：粘贴的图片 / 上传的文件 */
@Data
public class TaskFile {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    /** 上传人 */
    private Long personId;
    /** 绑定到哪个任务；NULL = 已上传未发送 */
    private Long taskId;
    private String name;
    /** 服务器存储绝对路径 */
    private String path;
    private String mime;
    private Long size;
    private LocalDateTime createdAt;
}
