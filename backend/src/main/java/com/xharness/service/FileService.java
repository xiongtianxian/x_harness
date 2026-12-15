package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.TaskFile;
import com.xharness.mapper.TaskFileMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 聊天附件：上传落盘、任务绑定、执行前复制进工作区。
 * <p>
 * 文件本体存 {harness.file-dir}/{projectId}/yyyyMM/uuid.ext，不进 Git；
 * 执行任务时复制到 worktree 的 .harness/attachments/task-{id}/ 并在提示词里给出路径，
 * 同时把 .harness/ 写进 git 本地 exclude，避免被 commitAndPush 的 git add -A 带进提交。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileService {

    private static final long MAX_SIZE = 20L * 1024 * 1024;

    private final TaskFileMapper fileMapper;
    private final HarnessProperties props;

    public TaskFile save(Long projectId, Long personId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BizException("文件为空");
        if (file.getSize() > MAX_SIZE) throw new BizException("单个文件不能超过 20MB");
        String original = StringUtils.hasText(file.getOriginalFilename()) ? file.getOriginalFilename() : "file";
        String name = sanitizeName(original);
        String ext = extensionOf(name);
        String subDir = projectId + "/" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
        Path dir = Path.of(props.getFileDir(), subDir);
        try {
            Files.createDirectories(dir);
            String stored = UUID.randomUUID().toString().replace("-", "") + (ext.isEmpty() ? "" : "." + ext);
            Path target = dir.resolve(stored).toAbsolutePath();
            file.transferTo(target.toFile());

            TaskFile tf = new TaskFile();
            tf.setProjectId(projectId);
            tf.setPersonId(personId);
            tf.setName(name);
            tf.setPath(target.toString());
            tf.setMime(file.getContentType());
            tf.setSize(file.getSize());
            fileMapper.insert(tf);
            return tf;
        } catch (Exception e) {
            throw new BizException("文件保存失败: " + e.getMessage());
        }
    }

    public TaskFile get(Long id) {
        TaskFile f = fileMapper.selectById(id);
        if (f == null) throw new BizException("文件不存在");
        return f;
    }

    public List<TaskFile> filesOf(Long taskId) {
        return fileMapper.selectList(new LambdaQueryWrapper<TaskFile>()
                .eq(TaskFile::getTaskId, taskId)
                .orderByAsc(TaskFile::getId));
    }

    /** 把「本人上传、同项目、尚未绑定任务」的文件绑定到任务 */
    public void bindToTask(Long taskId, List<Long> fileIds, Long personId, Long projectId) {
        if (fileIds == null) return;
        for (Long id : fileIds) {
            if (id == null) continue;
            TaskFile f = fileMapper.selectById(id);
            if (f == null) continue;
            if (!f.getPersonId().equals(personId) || !f.getProjectId().equals(projectId)) continue;
            if (f.getTaskId() != null) continue;
            fileMapper.update(null, new LambdaUpdateWrapper<TaskFile>()
                    .eq(TaskFile::getId, id)
                    .set(TaskFile::getTaskId, taskId));
        }
    }

    /**
     * 执行前把附件复制进工作区，返回相对目录（如 .harness/attachments/task-32）。
     * 没有可复制的文件时返回 null。
     */
    public String stageIntoWorktree(List<TaskFile> files, String worktree, Long taskId) {
        if (files == null || files.isEmpty()) return null;
        String rel = ".harness/attachments/task-" + taskId;
        Path dir = Path.of(worktree, rel);
        int copied = 0;
        try {
            Files.createDirectories(dir);
            for (TaskFile f : files) {
                Path src = Path.of(f.getPath());
                if (!Files.exists(src)) continue;
                Files.copy(src, dir.resolve(f.getName()), StandardCopyOption.REPLACE_EXISTING);
                copied++;
            }
        } catch (Exception e) {
            log.warn("复制任务附件到工作区失败: {}", e.getMessage());
        }
        if (copied == 0) return null;
        ensureGitExclude(worktree);
        return rel;
    }

    /** 把 .harness/ 加入 git 本地 exclude：附件是执行输入，不应进提交 */
    private void ensureGitExclude(String worktree) {
        try {
            ProcessBuilder pb = new ProcessBuilder("git", "rev-parse", "--git-path", "info/exclude");
            pb.directory(new File(worktree));
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            p.waitFor(5, TimeUnit.SECONDS);
            if (out.isBlank()) return;
            Path exclude = Path.of(worktree).resolve(out).normalize();
            if (exclude.getParent() != null) Files.createDirectories(exclude.getParent());
            String content = Files.exists(exclude) ? Files.readString(exclude, StandardCharsets.UTF_8) : "";
            if (!content.contains(".harness/")) {
                Files.writeString(exclude, content + "\n# x-harness 任务附件（执行输入，不提交）\n.harness/\n",
                        StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            log.warn("写入 git exclude 失败: {}", e.getMessage());
        }
    }

    /** 文件名只保留安全字符，避免路径穿越 */
    private String sanitizeName(String raw) {
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replaceAll("[\\r\\n\\t\\u0000]", "").replaceAll("[<>:\"|?*]", "_").trim();
        if (base.isEmpty()) base = "file";
        return base.length() > 120 ? base.substring(base.length() - 120) : base;
    }

    private String extensionOf(String name) {
        int i = name.lastIndexOf('.');
        if (i < 0 || i == name.length() - 1) return "";
        String ext = name.substring(i + 1).toLowerCase();
        return ext.matches("[a-z0-9]{1,8}") ? ext : "";
    }
}
