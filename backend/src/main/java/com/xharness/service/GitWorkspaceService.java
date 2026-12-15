package com.xharness.service;

import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.Person;
import com.xharness.entity.Project;
import com.xharness.entity.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 中心机 Git 工作区管理：项目 clone、个人分支 worktree 创建/回收。
 * MVP 用 ProcessBuilder 调 git，凭据由 GitLab token 注入 URL。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitWorkspaceService {

    private final HarnessProperties props;
    private final PersonService personService;
    private final ProjectService projectService;
    private final com.xharness.mapper.AgentSessionMapper sessionMapper;

    /**
     * 项目工作目录：{workspace-root}/{项目名}。
     * 统一由中心机配置推导，不从前端录入。
     */
    public static String workDirOf(String workspaceRoot, String projectName) {
        String name = projectName == null ? "" : projectName.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (name.isEmpty()) name = "project";
        return Paths.get(workspaceRoot, name).toString();
    }

    /** 项目在中心机的工作目录 */
    public Path projectWorkDir(Project project) {
        return Paths.get(workDirOf(props.getWorkspaceRoot(), project.getName()));
    }

    /** 项目仓库 clone 目录：{工作目录}/repo */
    public Path projectRepo(Project project) {
        return projectWorkDir(project).resolve("repo");
    }

    /** 会话的个人分支 worktree 目录：{工作目录}/worktrees/session-{id} */
    public Path sessionWorktree(AgentSession session, Project project) {
        return projectWorkDir(project).resolve("worktrees").resolve("session-" + session.getId());
    }

    /** 确保项目仓库已 clone（带 token 的私库） */
    public void ensureRepo(Project project, Long actorPersonId) {
        Path repo = projectRepo(project);
        if (Files.exists(repo.resolve(".git"))) {
            return;
        }
        try {
            Files.createDirectories(repo.getParent());
            String token = personService.getGitlabToken(actorPersonId);
            String url = withToken(project.getRepoUrl(), token);
            exec(List.of("git", "clone", url, repo.toString()), repo.getParent().toFile(), null);
            // token 只在 clone/push 时临时使用，不留在 .git/config 里
            if (StringUtils.hasText(token) && project.getRepoUrl().startsWith("http")) {
                exec(List.of("git", "remote", "set-url", "origin", project.getRepoUrl()), repo.toFile(), null);
            }
            log.info("项目仓库已 clone: {}", repo);
        } catch (Exception e) {
            // 保留异常类型：目录无写权限、git 不存在、鉴权失败等原因不能都含糊成「clone 失败」
            throw new BizException("准备工作区失败（" + project.getRepoUrl() + "）: "
                    + e.getClass().getSimpleName() + " - " + e.getMessage()
                    + "；请确认中心机对 " + props.getWorkspaceRoot() + " 有写权限，且 Git 地址/令牌可用");
        }
    }

    /**
     * 为会话准备个人分支 worktree，并在**每次任务执行前**同步远端：
     * 先合并远端同名个人分支（用户可能线下更新过），再合并最新主干，确保本次执行基于最新代码。
     */
    public String ensureWorktree(AgentSession session, Project project, Long actorPersonId) {
        ensureRepo(project, actorPersonId);
        Path repo = projectRepo(project);
        Path wt = sessionWorktree(session, project);
        String branch = session.getBranchName();
        String token = personService.getGitlabToken(actorPersonId);

        // 每次执行前都拉一次远端：拉不到就不跑，避免在过期代码上改
        if (!fetchOrigin(repo, project, token)) {
            throw new BizException("拉取项目最新代码失败，请检查网络与 GitLab Token 后重试");
        }

        if (!Files.exists(wt.resolve(".git"))) {
            try {
                Files.createDirectories(wt.getParent());
                boolean branchExists = execQuiet(List.of("git", "rev-parse", "--verify", branch), repo.toFile());
                List<String> cmd = branchExists
                        ? List.of("git", "worktree", "add", wt.toString(), branch)
                        : List.of("git", "worktree", "add", "-b", branch, wt.toString(), baseRef(repo, project.getDefaultBranch()));
                exec(cmd, repo.toFile(), null);
                log.info("worktree 已创建: {} (分支 {})", wt, branch);
            } catch (Exception e) {
                throw new BizException("创建 worktree 失败: " + e.getMessage());
            }
        }

        syncWorktree(wt, repo, branch, project);
        return wt.toString();
    }

    /** 用带 token 的地址拉取（origin 里不存 token），失败返回 false */
    private boolean fetchOrigin(Path repo, Project project, String token) {
        String url = withToken(project.getRepoUrl(), token);
        try {
            exec(List.of("git", "fetch", url, "+refs/heads/*:refs/remotes/origin/*", "--prune"), repo.toFile(), null);
            return true;
        } catch (Exception e) {
            log.warn("拉取远端失败 {}: {}", project.getRepoUrl(), e.getMessage());
            return false;
        }
    }

    /**
     * 工作区同步：把未提交改动先落一次本地提交（避免阻塞合并），
     * 再依次合并远端个人分支与最新主干。冲突时中止合并并报错，由用户线下处理。
     */
    private void syncWorktree(Path wt, Path repo, String branch, Project project) {
        try {
            String dirty = execCapture(List.of("git", "status", "--porcelain"), wt.toFile());
            if (!dirty.isBlank()) {
                exec(List.of("git", "add", "-A"), wt.toFile(), null);
                exec(List.of("git", "-c", "user.name=harness", "-c", "user.email=harness@localhost",
                        "commit", "-m", "wip: 任务开始前自动保存本地改动"), wt.toFile(), null);
                log.info("任务前存在未提交改动，已自动保存: {}", wt);
            }
            if (execQuiet(List.of("git", "rev-parse", "--verify", "origin/" + branch), wt.toFile())) {
                mergeRef(wt, "origin/" + branch);
            }
            String base = baseRef(repo, project.getDefaultBranch());
            if (!"HEAD".equals(base)) {
                mergeRef(wt, base);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("同步最新代码失败: " + e.getMessage());
        }
    }

    /** 合并指定引用；冲突时中止合并并抛出可操作的提示 */
    private void mergeRef(Path wt, String ref) {
        try {
            exec(List.of("git", "-c", "user.name=harness", "-c", "user.email=harness@localhost",
                    "merge", "--no-edit", ref), wt.toFile(), null);
            log.info("已合并 {} 到任务分支", ref);
        } catch (Exception e) {
            try {
                execQuiet(List.of("git", "merge", "--abort"), wt.toFile());
            } catch (Exception ignored) {
                // 没有进行中的合并时忽略
            }
            throw new BizException("同步最新代码失败：当前分支与 " + ref + " 存在冲突，请先在线下合并该分支后再执行任务");
        }
    }

    /** 个人分支的起点：优先 origin/默认分支，其次本地默认分支，最后当前 HEAD */
    private String baseRef(Path repo, String defaultBranch) {
        String db = StringUtils.hasText(defaultBranch) ? defaultBranch : "main";
        if (execQuiet(List.of("git", "rev-parse", "--verify", "origin/" + db), repo.toFile())) return "origin/" + db;
        if (execQuiet(List.of("git", "rev-parse", "--verify", db), repo.toFile())) return db;
        return "HEAD";
    }

    /**
     * 任务完成后提交个人分支改动并推送。
     * <p>
     * 失败直接抛出，由 TaskDispatcher 把任务置为 FAILED —— 不能让用户看到「任务成功」但远端没有提交。
     * 没有代码改动时也推送一次分支，保证远端能看到该分支、用户可以合并。
     */
    public void commitAndPush(AgentSession session, String message, Long actorPersonId) {
        Project project = projectService.get(projectIdOf(session));
        Path wt = sessionWorktree(session, project);
        String token = personService.getGitlabToken(actorPersonId);
        // 只有 http(s) 私库才必须配 token；本地 file:// 测试仓库不需要
        if (!StringUtils.hasText(token) && project.getRepoUrl().startsWith("http")) {
            throw new BizException("执行人未配置 GitLab Token，无法提交并推送分支，请到个人中心配置");
        }
        try {
            exec(List.of("git", "add", "-A"), wt.toFile(), null);
            String staged = execCapture(List.of("git", "diff", "--cached", "--name-only"), wt.toFile());
            if (staged.isBlank()) {
                log.info("无代码改动，仅推送分支基线: {}", session.getBranchName());
            } else {
                Person actor = personService.getRaw(actorPersonId);
                String email = actor.getGitlabUser() != null ? actor.getGitlabUser() + "@localhost" : "agent@localhost";
                exec(List.of("git", "-c", "user.name=" + actor.getName(), "-c", "user.email=" + email,
                        "commit", "-m", message), wt.toFile(), null);
            }
            // 显式使用当前 token 推送：clone 时写入的地址可能已失效（用户换过 token）
            exec(List.of("git", "push", withToken(project.getRepoUrl(), token),
                    "refs/heads/" + session.getBranchName() + ":refs/heads/" + session.getBranchName()), wt.toFile(), null);
            log.info("改动已提交并推送: {}", session.getBranchName());
        } catch (Exception e) {
            throw new BizException("提交/推送失败: " + e.getMessage());
        }
    }

    /**
     * 会话分支相对主干的合并状态：领先 / 落后多少个提交，用于提示用户及时线下合并。
     */
    public java.util.Map<String, Object> mergeStatus(AgentSession session, Long viewerPersonId) {
        Project project = projectService.get(projectIdOf(session));
        String branch = session.getBranchName();
        java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("branch", branch);
        Path repo = projectRepo(project);
        if (!Files.exists(repo.resolve(".git"))) {
            r.put("available", false);
            r.put("message", "该项目还没有执行过任务，分支尚未创建");
            return r;
        }
        boolean fetched = fetchOrigin(repo, project, personService.getGitlabToken(viewerPersonId));
        r.put("fetched", fetched);
        String ref = execQuiet(List.of("git", "rev-parse", "--verify", "origin/" + branch), repo.toFile())
                ? "origin/" + branch
                : (execQuiet(List.of("git", "rev-parse", "--verify", branch), repo.toFile()) ? branch : null);
        if (ref == null) {
            r.put("available", false);
            r.put("message", "分支还没有提交或尚未推送");
            return r;
        }
        String base = baseRef(repo, project.getDefaultBranch());
        try {
            String out = execCapture(List.of("git", "rev-list", "--left-right", "--count", ref + "..." + base), repo.toFile());
            String[] parts = out.trim().split("\\s+");
            long ahead = Long.parseLong(parts[0]);
            long behind = Long.parseLong(parts[1]);
            r.put("available", true);
            r.put("base", base);
            r.put("ahead", ahead);
            r.put("behind", behind);
            r.put("merged", ahead == 0);
        } catch (Exception e) {
            r.put("available", false);
            r.put("message", "读取分支状态失败: " + e.getMessage());
        }
        return r;
    }

    /** 关闭会话时移除 worktree（个人分支与已推送提交保留） */
    public void removeWorktree(AgentSession session, Project project) {
        Path wt = sessionWorktree(session, project);
        if (!Files.exists(wt)) return;
        Path repo = projectRepo(project);
        try {
            if (Files.exists(repo.resolve(".git"))) {
                execQuiet(List.of("git", "worktree", "remove", "--force", wt.toString()), repo.toFile());
                execQuiet(List.of("git", "worktree", "prune"), repo.toFile());
            }
        } catch (Exception e) {
            log.warn("worktree remove 失败 {}: {}", wt, e.getMessage());
        }
        deleteRecursively(wt);
    }

    /** 每天凌晨清理已关闭/不存在会话遗留的 worktree 目录 */
    @org.springframework.scheduling.annotation.Scheduled(cron = "0 30 3 * * ?")
    public void cleanupClosedWorktrees() {
        Path root = Paths.get(props.getWorkspaceRoot());
        if (!Files.isDirectory(root)) return;
        try (java.util.stream.Stream<Path> projects = Files.list(root)) {
            for (Path projectDir : projects.toList()) {
                Path wts = projectDir.resolve("worktrees");
                if (!Files.isDirectory(wts)) continue;
                Path repo = projectDir.resolve("repo");
                try (java.util.stream.Stream<Path> dirs = Files.list(wts)) {
                    for (Path wt : dirs.toList()) {
                        String name = wt.getFileName().toString();
                        if (!name.startsWith("session-")) continue;
                        long sessionId;
                        try {
                            sessionId = Long.parseLong(name.substring("session-".length()));
                        } catch (Exception e) {
                            continue;
                        }
                        AgentSession s = sessionMapper.selectById(sessionId);
                        if (s != null && "ACTIVE".equals(s.getStatus())) continue;
                        if (Files.exists(repo.resolve(".git"))) {
                            execQuiet(List.of("git", "worktree", "remove", "--force", wt.toString()), repo.toFile());
                            execQuiet(List.of("git", "worktree", "prune"), repo.toFile());
                        }
                        deleteRecursively(wt);
                        log.info("已清理遗留 worktree: {}", wt);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("清理遗留 worktree 失败: {}", e.getMessage());
        }
    }

    private void deleteRecursively(Path dir) {
        try {
            if (!Files.exists(dir)) return;
            try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
            }
        } catch (Exception e) {
            log.warn("删除目录失败 {}: {}", dir, e.getMessage());
        }
    }

    /** 当前 HEAD 提交号；仓库还没有任何提交时返回 null */
    public String headSha(String worktree) {
        try {
            String sha = execCapture(List.of("git", "rev-parse", "HEAD"), new File(worktree)).trim();
            return sha.isEmpty() ? null : sha;
        } catch (Exception e) {
            return null;
        }
    }

    private Long projectIdOf(AgentSession s) {
        return s.getProjectId();
    }

    private String withToken(String repoUrl, String token) {
        if (token == null || !repoUrl.startsWith("http")) {
            return repoUrl;
        }
        return repoUrl.replace("://", "://oauth2:" + token + "@");
    }

    private void exec(List<String> cmd, File dir, String[] env) throws Exception {
        String out = execCapture(cmd, dir);
        log.debug("git 命令 {} -> {}", String.join(" ", cmd.subList(0, Math.min(2, cmd.size()))), out.trim());
    }

    private boolean execQuiet(List<String> cmd, File dir) {
        try {
            execCapture(cmd, dir);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String execCapture(List<String> cmd, File dir) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        int code = p.waitFor();
        if (code != 0) {
            throw new BizException("git 命令失败(code=" + code + "): " + maskCredentials(sb.toString()));
        }
        return sb.toString();
    }

    /** 错误信息里可能出现 https://oauth2:token@host 这类地址，统一脱敏 */
    private String maskCredentials(String text) {
        return text == null ? null : text.replaceAll("://[^/@\\s]+@", "://***@");
    }
}
