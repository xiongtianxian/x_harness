package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.entity.TaskFile;
import com.xharness.security.AccessService;
import com.xharness.service.FileService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 聊天附件：上传与读取。
 * 读取接口支持 ?token= 方式（img 标签无法设置请求头），鉴权仍按项目权限校验。
 */
@RestController
@RequestMapping("/files")
@RequiredArgsConstructor
public class FileController {

    private final FileService fileService;
    private final AccessService access;

    /** 上传附件（图片粘贴也走这里）：返回文件 id，发送任务时通过 fileIds 绑定 */
    @PostMapping("/upload")
    public Result<TaskFile> upload(@RequestParam("file") MultipartFile file,
                                   @RequestParam Long projectId) {
        access.requireProject(projectId);
        TaskFile saved = fileService.save(projectId, access.currentPersonId(), file);
        // 服务器路径不下发给前端
        saved.setPath(null);
        return Result.ok(saved);
    }

    /** 读取文件内容：图片用于消息内缩略图预览 */
    @GetMapping("/{id}/raw")
    public ResponseEntity<Resource> raw(@PathVariable Long id) {
        TaskFile f = fileService.get(id);
        access.requireProject(f.getProjectId());
        Path path = Path.of(f.getPath());
        if (!Files.exists(path)) {
            return ResponseEntity.notFound().build();
        }
        MediaType mt = MediaType.APPLICATION_OCTET_STREAM;
        if (StringUtils.hasText(f.getMime())) {
            try {
                mt = MediaType.parseMediaType(f.getMime());
            } catch (Exception ignored) {
                // 非法 mime 时按二进制返回
            }
        }
        String disposition = ContentDisposition.inline()
                .filename(f.getName(), StandardCharsets.UTF_8)
                .build().toString();
        return ResponseEntity.ok()
                .contentType(mt)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .body(new FileSystemResource(path));
    }
}
