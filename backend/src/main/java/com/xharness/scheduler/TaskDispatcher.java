package com.xharness.scheduler;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.xharness.config.HarnessProperties;
import com.xharness.dto.AgentBrief;
import com.xharness.dto.ModelExec;
import com.xharness.dto.TokenUsage;
import com.xharness.entity.Agent;
import com.xharness.entity.AgentSession;
import com.xharness.entity.AiTask;
import com.xharness.entity.McpServer;
import com.xharness.entity.Memory;
import com.xharness.entity.Person;
import com.xharness.entity.Project;
import com.xharness.entity.Skill;
import com.xharness.entity.TaskAgentRun;
import com.xharness.executor.AgentExecutor;
import com.xharness.executor.ExecutionContext;
import com.xharness.mapper.AgentMapper;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.PersonMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.mapper.TaskAgentRunMapper;
import com.xharness.monitor.SseService;
import com.xharness.security.JwtUtil;
import com.xharness.service.AgentService;
import com.xharness.service.ContractService;
import com.xharness.service.GitWorkspaceService;
import com.xharness.service.MemoryService;
import com.xharness.service.MemoryConfigService;
import com.xharness.service.ModelService;
import com.xharness.service.NotificationService;
import com.xharness.service.SessionService;
import com.xharness.service.SessionTeamService;
import com.xharness.service.SkillService;
import com.xharness.service.TaskMemoryService;
import com.xharness.service.TaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * 任务派单调度器。
 * 核心规则（定稿模型）：一人×一项目×一个个人分支 = 一个会话，会话内严格串行，
 * 不同会话之间并行派发，互不阻塞。从架构上消除 Git 冲突。
 * <p>
 * 多智能体协作：一条任务可以按顺序接力多个智能体（主控 → 执行 → 审查），
 * 每个成员使用自己绑定的模型与 API Key，上一个成员的产出作为下一个成员的输入，
 * 全部阶段结束后统一提交一次分支，保证一个任务对应一个 commit。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskDispatcher {

    private final AiTaskMapper taskMapper;
    private final ProjectMapper projectMapper;
    private final PersonMapper personMapper;
    private final AgentMapper agentMapper;
    private final TaskAgentRunMapper runMapper;
    private final HarnessProperties props;
    private final GitWorkspaceService gitWorkspace;
    private final TaskService taskService;
    private final SessionService sessionService;
    private final SessionTeamService teamService;
    private final AgentService agentService;
    private final ModelService modelService;
    private final SseService sseService;
    private final SkillService skillService;
    private final AgentExecutor executor;
    private final MemoryService memoryService;
    private final MemoryConfigService memoryConfigService;
    private final TaskMemoryService taskMemoryService;
    private final com.xharness.service.RecallService recallService;
    private final ContractService contractService;
    private final NotificationService notificationService;
    private final JwtUtil jwtUtil;
    private final com.xharness.service.QuestionService questionService;
    private final com.xharness.service.FileService fileService;
    private final com.xharness.service.SkillSelector skillSelector;

    /** 会话 -> 正在执行任务的取消信号（用于 cancel RUNNING 任务） */
    private final Map<Long, AtomicBoolean> runningSignals = new ConcurrentHashMap<>();
    /** 本调度器持有的会话锁，防止并发批次重复派发同一会话 */
    private final Set<Long> sessionLocks = ConcurrentHashMap.newKeySet();
    /** 派发线程池：不同会话并行执行 */
    private final ExecutorService dispatchPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "harness-dispatch");
        t.setDaemon(true);
        return t;
    });

    @Scheduled(fixedDelayString = "${harness.dispatch-interval-ms:2000}")
    public void dispatch() {
        List<AiTask> queued = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getStatus, "QUEUED")
                .orderByAsc(AiTask::getId));
        if (queued.isEmpty()) return;

        Map<Long, List<AiTask>> bySession = queued.stream()
                .collect(Collectors.groupingBy(AiTask::getSessionId));

        for (Map.Entry<Long, List<AiTask>> entry : bySession.entrySet()) {
            Long sessionId = entry.getKey();
            if (!sessionLocks.add(sessionId)) continue; // 该会话已有任务在派发

            // 会话已关闭/不存在：直接取消排队任务，不能把改动写进已关闭会话的分支
            AgentSession session;
            try {
                session = sessionService.get(sessionId);
            } catch (Exception e) {
                session = null;
            }
            if (session == null || !"ACTIVE".equals(session.getStatus())) {
                for (AiTask t : entry.getValue()) cancelQueued(t, "会话已关闭，任务已取消");
                sessionLocks.remove(sessionId);
                continue;
            }

            // 串行核心：该会话下若已有 RUNNING 任务，跳过
            long running = taskMapper.selectCount(new LambdaQueryWrapper<AiTask>()
                    .eq(AiTask::getSessionId, sessionId)
                    .eq(AiTask::getStatus, "RUNNING"));
            if (running > 0) {
                sessionLocks.remove(sessionId);
                continue;
            }

            AiTask next = entry.getValue().get(0);
            dispatchPool.submit(() -> {
                try {
                    launch(next);
                } catch (Throwable t) {
                    // Error（OOM/类初始化失败等）不会被 launch 内的 catch(Exception) 捕获，
                    // 这里兜底：保证任务一定落到终态，并把异常打到日志里，而不是让线程静默消失
                    log.error("任务 {} 的派发线程异常退出", next.getId(), t);
                    try {
                        sseService.pushLog(next.getId(), "ERROR", "执行线程异常退出: " + t);
                        finish(next, "FAILED", null, "执行线程异常退出: " + t, null);
                    } catch (Throwable ignore) {
                        // 兜底失败时至少保留上面的 log
                    }
                } finally {
                    sessionLocks.remove(sessionId);
                }
            });
        }
    }

    /** 看门狗：RUNNING 但已没有活跃执行线程的任务（线程异常丢失，而非服务重启）定期回收，避免永久卡死 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void reapOrphanRunning() {
        List<AiTask> running = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getStatus, "RUNNING"));
        if (running.isEmpty()) return;
        LocalDateTime now = LocalDateTime.now();
        for (AiTask t : running) {
            if (runningSignals.containsKey(t.getSessionId())) continue;
            // 刚被 claim、尚未登记信号的极短窗口内不误杀
            if (t.getStartedAt() != null && t.getStartedAt().isAfter(now.minusMinutes(2))) continue;
            log.warn("任务 {} 处于 RUNNING 但没有活跃执行线程，回收为 FAILED", t.getId());
            runMapper.update(null, new LambdaUpdateWrapper<TaskAgentRun>()
                    .eq(TaskAgentRun::getTaskId, t.getId())
                    .eq(TaskAgentRun::getStatus, "RUNNING")
                    .set(TaskAgentRun::getStatus, "FAILED")
                    .set(TaskAgentRun::getErrorMsg, "执行线程已丢失")
                    .set(TaskAgentRun::getFinishedAt, now));
            sseService.pushLog(t.getId(), "ERROR", "执行线程已丢失，任务已回收，可重试");
            finish(t, "FAILED", null, "执行线程已丢失（服务异常），任务已回收，可重试", null);
        }
    }

    /** 取消仍处于 QUEUED 的任务 */
    private void cancelQueued(AiTask task, String reason) {
        int n = taskMapper.update(null, new LambdaUpdateWrapper<AiTask>()
                .eq(AiTask::getId, task.getId())
                .eq(AiTask::getStatus, "QUEUED")
                .set(AiTask::getStatus, "CANCELLED")
                .set(AiTask::getErrorMsg, reason)
                .set(AiTask::getFinishedAt, java.time.LocalDateTime.now()));
        if (n > 0) {
            sseService.pushLog(task.getId(), "WARN", reason);
            sseService.pushStatus(task.getId(), task.getProjectId(), "CANCELLED");
        }
    }

    /** 原子抢占任务：只有 status 仍为 QUEUED 才能置为 RUNNING */
    private boolean claim(AiTask task) {
        LocalDateTime startedAt = LocalDateTime.now();
        LambdaUpdateWrapper<AiTask> uw = new LambdaUpdateWrapper<AiTask>()
                .eq(AiTask::getId, task.getId())
                .eq(AiTask::getStatus, "QUEUED")
                .set(AiTask::getStatus, "RUNNING")
                .set(AiTask::getStartedAt, startedAt);
        boolean ok = taskMapper.update(null, uw) > 0;
        if (ok) task.setStartedAt(startedAt);
        return ok;
    }

    private void launch(AiTask task) {
        if (!claim(task)) return;
        sseService.pushStatus(task.getId(), task.getProjectId(), "RUNNING");
        sseService.pushLog(task.getId(), "INFO", "任务已派发，准备执行环境");

        AtomicBoolean cancelSignal = new AtomicBoolean(false);
        runningSignals.put(task.getSessionId(), cancelSignal);
        log.info("任务 {} 的执行线程已启动", task.getId());

        try {
            AgentSession session = sessionService.get(task.getSessionId());
            Project project = projectMapper.selectById(task.getProjectId());
            Person assignee = personMapper.selectById(task.getAssigneeId());
            if (project == null || assignee == null) {
                throw new IllegalStateException("项目或执行人不存在");
            }

            // 克隆 / 提交 / 推送一律用任务发起人（用户本人）的 GitLab 身份
            Long actorId = task.getAssignerId() != null ? task.getAssignerId() : assignee.getId();
            // 按发起人身份准备个人分支 worktree
            String worktree = gitWorkspace.ensureWorktree(session, project, actorId);
            task.setWorktreePath(worktree);
            // 任务真正开始前的 HEAD：智能体可能自己 commit（Orca 常这么做），
            // 所以基准必须在这里记，否则归档时算不出本次任务产出的文档。
            String headBefore = gitWorkspace.headSha(worktree);
            sseService.pushLog(task.getId(), "INFO", "工作目录就绪（已同步远端最新代码与主干）: " + worktree);

            // 用户附件：复制进工作区（.harness/ 已写进 git exclude，不会被提交）
            List<com.xharness.entity.TaskFile> attachments = fileService.filesOf(task.getId());

            // 相同问题复用：问题高度相似、且代码自那次任务后没有新提交 → 直接返回上次结论，不调用模型
            if (attachments.isEmpty() && props.getReuse().isEnabled()) {
                try {
                    AiTask reusable = taskMemoryService.findReusable(project.getId(), task.getPrompt(), task.getId(),
                            props.getReuse().getWindowMinutes(), props.getReuse().getSimilarity());
                    boolean codeUnchanged = !props.getReuse().isRequireCodeUnchanged()
                            || headUnchangedSince(reusable, headBefore);
                    if (reusable != null && codeUnchanged) {
                        String note = "♻️ 本次问题与任务 #" + reusable.getId() + " 高度相同"
                                + (props.getReuse().isRequireCodeUnchanged() ? "，且代码自那之后没有变化" : "")
                                + "，直接复用上次结论（未重新调用模型）。";
                        sseService.pushLog(task.getId(), "INFO", note);
                        remember(task.getId(), task.getAssignerId(), project.getId(),
                                "复用任务 #" + reusable.getId() + " 的结论");
                        finish(task, "DONE", "reuse#" + reusable.getId(), null,
                                note + "\n\n" + reusable.getResultText());
                        return;
                    }
                } catch (Exception e) {
                    log.debug("相同问题复用判断失败（忽略）: {}", e.getMessage());
                }
            }

            String attachDir = fileService.stageIntoWorktree(attachments, worktree, task.getId());
            if (attachDir != null) {
                sseService.pushLog(task.getId(), "INFO", "已加载用户附件 " + attachments.size() + " 个到 " + attachDir);
            }

            // 解析本轮参战智能体（有序）：主控在前，其余按顺序接力
            List<AgentBrief> team = teamService.resolve(session.getId(), task.getAgentIds(), task.getAssignerId());
            if (team.isEmpty()) {
                throw new IllegalStateException("会话未绑定智能体，请先在会话团队里选择智能体");
            }
            boolean teamMode = team.size() > 1;
            sseService.pushLog(task.getId(), "INFO", teamMode
                    ? "多智能体协作：共 " + team.size() + " 位成员 → " + team.stream().map(AgentBrief::getName).collect(Collectors.joining(" → "))
                    : "单智能体执行：" + team.get(0).getName());

            // 召回本项目已生效记忆（轻量线索，不替代契约与 docs 文档），失败不影响任务
            List<Memory> recalled = List.of();
            try {
                recalled = memoryService.recallForTask(project.getId(), task.getAssignerId(), task.getPrompt(),
                        memoryConfigService.topK());
                if (!recalled.isEmpty()) {
                    sseService.pushLog(task.getId(), "INFO", "召回项目记忆 " + recalled.size() + " 条（仅作辅助，冲突以契约为准）");
                }
            } catch (Exception e) {
                log.debug("记忆召回失败（忽略）: {}", e.getMessage());
            }
            String basePrompt = taskService.buildPrompt(project, task.getPrompt(), worktree, recalled,
                    contractService.latestContent(project.getId()));
            if (attachDir != null) {
                StringBuilder attach = new StringBuilder()
                        .append("\n\n【用户附件】本次任务附带 ").append(attachments.size())
                        .append(" 个文件，已放入工作区目录 ").append(attachDir).append("/：\n");
                for (com.xharness.entity.TaskFile f : attachments) {
                    attach.append("  - ").append(f.getName())
                            .append("（").append(attachDir).append("/").append(f.getName()).append("）\n");
                }
                attach.append("图片可直接用 Read 工具查看；文档类附件请先阅读再动手。\n");
                basePrompt += attach;
            }
            // 统一经验召回：强命中给完整历史结论，弱命中只给线索；诊断信息写进执行日志便于调参
            int strongCnt = 0;
            int weakCnt = 0;
            try {
                com.xharness.service.RecallService.RecallResult rr = recallService.recall(
                        project.getId(), session.getId(), task.getPrompt(), task.getId());
                sseService.pushLog(task.getId(), "DEBUG", rr.diagnostic());
                String hint = recallService.buildPromptHint(rr);
                strongCnt = rr.strong().size();
                weakCnt = rr.weak().size();
                if (!hint.isEmpty()) {
                    basePrompt += hint;
                    sseService.pushLog(task.getId(), "INFO", "历史经验召回：强命中 " + strongCnt + " 条，弱线索 "
                            + weakCnt + " 条，已注入提示词（可直接复用历史结论，减少重复探索）");
                }
            } catch (Exception e) {
                log.debug("历史经验召回失败（忽略）: {}", e.getMessage());
            }
            remember(task.getId(), task.getAssignerId(), project.getId(),
                    "任务开始：" + clamp(task.getPrompt(), 300) + "；召回记忆 " + recalled.size()
                            + " 条，经验强命中 " + strongCnt + " 条/弱线索 " + weakCnt + " 条");
            List<String> outputs = new ArrayList<>();
            String prior = null;

            for (int i = 0; i < team.size(); i++) {
                AgentBrief brief = team.get(i);
                if (cancelSignal.get()) {
                    finish(task, "CANCELLED", null, "任务被取消", null);
                    return;
                }
                Agent agent = agentMapper.selectById(brief.getId());
                if (agent == null) throw new IllegalStateException("智能体不存在: " + brief.getName());

                // 该智能体本次真正使用的模型：Key 取任务发起人自己的账号（平台不提供共享 Key）
                ModelExec exec = modelService.resolveExec(agent.getModelId(), task.getAssignerId());
                String modelKey = exec.getModelKey();
                String modelName = exec.getModelName();
                Map<String, String> env = exec.getEnv();
                if (env.isEmpty()) {
                    // 一个 Key 都没配就别硬跑：让任务失败并给出可操作的提示，胜过在 Orca 里 auth 报错
                    throw new IllegalStateException("当前账号（person_id=" + task.getAssignerId()
                            + "）还没有配置任何模型 API Key，请先到「个人中心 → 我的模型 Key」配置后再执行");
                }
                sseService.pushLog(task.getId(), "INFO", "模型就绪: "
                        + (modelName == null ? modelKey : modelName) + "（使用发起人账号的 Key）");
                // 供 Agent 提交记忆提案用的平台地址与受限 token（scope=agent，只能调记忆接口）
                Person assigner = personMapper.selectById(task.getAssignerId());
                if (assigner != null && assigner.getUsername() != null) {
                    env.put("HARNESS_API_BASE", props.getPublicBaseUrl() + "/api");
                    env.put("HARNESS_API_TOKEN", jwtUtil.generate(assigner.getId(), assigner.getUsername(),
                            assigner.getKind(), "agent"));
                }
                List<McpServer> mcps = agentService.runtimeMcp(agent.getId(), project.getId(),
                        props.getPublicBaseUrl(), task.getId(), task.getAssignerId(), env.get("HARNESS_API_TOKEN"));
                sseService.pushLog(task.getId(), "INFO", mcps.isEmpty() ? "MCP 就绪: 未绑定"
                        : "MCP 就绪: " + mcps.stream().map(McpServer::getName).collect(Collectors.joining(", ")));
                // 该智能体启用的技能：SKILL.md 全量同步到 Orca 目录（磁盘不耗 token），
                // 提示词只注入与任务相关的少量技能说明，其余仅列名称
                List<Skill> skills = skillService.enabledOf(agent.getId());
                com.xharness.service.SkillSelector.Split skillSplit = null;
                if (!skills.isEmpty()) {
                    skillService.materialize(skills);
                    skillSplit = skillSelector.split(task.getPrompt(), skills, props.getSkills());
                    if (skillSplit.focused.isEmpty()) {
                        sseService.pushLog(task.getId(), "INFO", "已加载技能 " + skills.size()
                                + " 个（仅列名称，未注入描述以节省 token）");
                    } else {
                        sseService.pushLog(task.getId(), "INFO", "已加载技能 " + skills.size() + " 个，相关："
                                + skillSplit.focused.stream().map(Skill::getName).collect(Collectors.joining("、"))
                                + "；其余 " + skillSplit.others.size() + " 个仅列名称以节省 token");
                    }
                }
                List<String> tools = agent.getBuiltinTools() == null || agent.getBuiltinTools().isBlank()
                        ? List.of()
                        : Arrays.stream(agent.getBuiltinTools().split("\\s*,\\s*")).filter(s -> !s.isBlank()).toList();

                // 本阶段的 token 用量容器：由执行器回填，结束后落到 task_agent_run 上
                TokenUsage usage = new TokenUsage();

                // 阶段记录：对话流里展示每个智能体在干什么
                TaskAgentRun run = new TaskAgentRun();
                run.setTaskId(task.getId());
                run.setAgentId(agent.getId());
                run.setAgentName(agent.getName());
                run.setAgentIcon(brief.getIcon());
                run.setRoleLabel(brief.getRoleLabel());
                run.setModelName(modelName);
                run.setModelKey(modelKey);
                run.setOrd(i);
                run.setAttempt(task.getVersion() == null ? 1 : task.getVersion() + 1);
                run.setStatus("RUNNING");
                run.setStartedAt(LocalDateTime.now());
                runMapper.insert(run);

                sseService.pushLog(task.getId(), "INFO", "阶段 " + (i + 1) + "/" + team.size()
                        + " · " + agent.getName() + "（" + brief.getRoleLabel() + " · " + (modelName == null ? "未绑定模型" : modelName) + "）开始");
                if (exec.getFallbackNote() != null) {
                    sseService.pushLog(task.getId(), "WARN", exec.getFallbackNote());
                }
                if (env.isEmpty()) {
                    sseService.pushLog(task.getId(), "WARN", "模型 " + modelName + " 未配置 API Key，执行时可能回退到运行时默认凭据");
                }

                ExecutionContext ctx = ExecutionContext.builder()
                        .task(task)
                        .agent(agent)
                        .modelKey(modelKey)
                        .modelName(modelName)
                        .modelEnv(env)
                        .systemPrompt(agent.getSystemPrompt())
                        .skills(skills)
                        .focusedSkills(skillSplit == null ? null : skillSplit.focused)
                        .otherSkills(skillSplit == null ? null : skillSplit.others)
                        .mcpServers(mcps)
                        .builtinTools(tools)
                        .workDir(worktree)
                        .prompt(basePrompt)
                        .docPath(project.getDocPath())
                        .projectId(project.getId())
                        .roleLabel(brief.getRoleLabel())
                        .teamMode(teamMode)
                        .priorOutputs(prior)
                        .log((level, msg) -> sseService.pushLog(task.getId(), level, msg))
                        .trace((kind, msg) -> sseService.pushTrace(task.getId(), kind, msg))
                        .cancelled(cancelSignal)
                        .usage(usage)
                        .build();

                try {
                    String out = executor.execute(ctx);
                    String text = out == null ? "" : out;
                    run.setStatus("DONE");
                    run.setOutput(clamp(text, 8000));
                    // 用量只记真实采集到的值：没拿到就保持 null（区分「未采集」与「真 0」）
                    if (!usage.isEmpty()) {
                        run.setInputTokens(usage.getInputTokens());
                        run.setOutputTokens(usage.getOutputTokens());
                        run.setNumTurns(usage.getNumTurns());
                        run.setOrcaSessionId(usage.getSessionId());
                        if (usage.getCostUsd() != null) run.setCostUsd(BigDecimal.valueOf(usage.getCostUsd()));
                    }
                    run.setFinishedAt(LocalDateTime.now());
                    runMapper.updateById(run);
                    outputs.add(text.trim());
                    prior = "【" + agent.getName() + "（" + brief.getRoleLabel() + "）产出】\n" + clamp(text, 3000);
                    remember(task.getId(), task.getAssignerId(), project.getId(),
                            "阶段 " + (i + 1) + "/" + team.size() + " · " + agent.getName() + "：" + clamp(text, 500));
                    sseService.pushLog(task.getId(), "SUCCESS", "阶段 " + (i + 1) + " 完成：" + agent.getName());
                } catch (InterruptedException e) {
                    run.setStatus("FAILED");
                    run.setErrorMsg("任务被取消");
                    run.setFinishedAt(LocalDateTime.now());
                    runMapper.updateById(run);
                    throw e;
                } catch (Exception e) {
                    run.setStatus("FAILED");
                    run.setErrorMsg(e.getMessage());
                    run.setFinishedAt(LocalDateTime.now());
                    runMapper.updateById(run);
                    sseService.pushLog(task.getId(), "ERROR", agent.getName() + " 执行失败: " + e.getMessage());
                    throw e;
                }
            }

            if (cancelSignal.get()) {
                finish(task, "CANCELLED", null, "任务被取消", null);
                return;
            }

            // 全部阶段结束，统一提交一次分支改动 + 统计本次沉淀的文档
            // 若本轮因循环控制提前收敛（可能停在半截改动上），不自动提交/推送，避免把不完整改动合入分支
            boolean loopLimited = outputs.stream().anyMatch(o -> o != null && o.contains("触发了循环控制上限"));
            if (loopLimited) {
                sseService.pushLog(task.getId(), "WARN",
                        "本次执行因循环控制提前收敛，工作区改动未自动提交；请核对后再决定是否继续");
            } else {
                gitWorkspace.commitAndPush(session, "task #" + task.getId() + ": " + task.getPrompt(), actorId);
            }
            // 记录任务结束时的 HEAD：下次相同问题靠它判断「代码是否真有变化」
            //（任务自己也可能提交文档，只看开始前 HEAD 会永远判定为“变了”，导致复用失效）
            String headAfter = gitWorkspace.headSha(worktree);
            List<String> docs = taskService.changedDocs(project, worktree, headBefore);
            if (docs.isEmpty()) {
                sseService.pushLog(task.getId(), "WARN", "本次任务未在 " + taskService.docPathOf(project)
                        + " 下产出或更新文档：结论没有沉淀，后续任务和其他人无法复用");
            } else {
                sseService.pushLog(task.getId(), "INFO", "本次沉淀文档 " + docs.size() + " 个: " + String.join(", ", docs));
            }
            String resultRef = (headBefore != null ? headBefore : "commit")
                    + " | docs=" + docs.size()
                    + " | head=" + (headAfter == null ? "" : headAfter);
            // 多智能体：对话正文只放最终一棒的产出 + 协作链路；各阶段产出在消息里按智能体展开
            String resultText = teamMode
                    ? "**协作链**：" + team.stream().map(AgentBrief::getName).collect(Collectors.joining(" → "))
                        + "\n\n" + outputs.get(outputs.size() - 1)
                    : outputs.get(0);
            resultText = clamp(resultText, 30000);
            remember(task.getId(), task.getAssignerId(), project.getId(),
                    "任务完成：沉淀文档 " + docs.size() + " 个；结论：" + clamp(resultText, 500));
            // 任务结论自动沉淀为项目记忆（autoApprove 开启则直接生效），让后续同类问题能召回
            try {
                memoryService.captureFromTask(project.getId(), task.getId(), task.getAssignerId(),
                        task.getTitle(), resultText);
            } catch (Exception e) {
                log.debug("自动沉淀任务记忆失败（忽略）: {}", e.getMessage());
            }
            // 同时沉淀经验卡（问题+结论摘要+实体+证据），供后续相似问题强/弱召回
            recallService.capture(project.getId(), session.getId(), task.getId(), task.getPrompt(), resultText);

            finish(task, "DONE", resultRef, null, resultText);
        } catch (InterruptedException e) {
            log.info("任务 {} 被中断", task.getId());
            sseService.pushLog(task.getId(), "WARN", "任务被取消");
            remember(task.getId(), task.getAssignerId(), task.getProjectId(), "任务被取消");
            finish(task, "CANCELLED", null, "任务被取消", null);
        } catch (Exception e) {
            String status = cancelSignal.get() ? "CANCELLED" : "FAILED";
            log.error("任务 {} 执行失败", task.getId(), e);
            sseService.pushLog(task.getId(), "ERROR", "执行失败: " + e.getMessage());
            remember(task.getId(), task.getAssignerId(), task.getProjectId(), "任务失败：" + e.getMessage());
            finish(task, status, null, e.getMessage(), null);
        } catch (Throwable t) {
            // Error 也要落终态并记录，否则线程静默消失、任务永远显示“执行中”
            log.error("任务 {} 执行线程异常终止", task.getId(), t);
            try {
                sseService.pushLog(task.getId(), "ERROR", "执行线程异常终止: " + t);
                remember(task.getId(), task.getAssignerId(), task.getProjectId(), "任务异常终止：" + t);
                finish(task, "FAILED", null, "执行线程异常终止: " + t, null);
            } catch (Throwable ignore) {
                // 收尾失败时保留 log
            }
        } finally {
            runningSignals.remove(task.getSessionId(), cancelSignal);
        }
    }

    /** 写一条任务过程记忆；失败不影响任务执行 */
    private void remember(Long taskId, Long userId, Long projectId, String content) {
        try {
            taskMemoryService.appendInternal(taskId, userId, projectId, content);
        } catch (Exception e) {
            log.debug("写入任务记忆失败: {}", e.getMessage());
        }
    }

    /**
     * 上次任务结束时的 HEAD 与本次开始时相同 → 期间没有新提交，可安全复用结论。
     * 优先读 resultRef 里的 head= 段（任务结束时记录）；旧数据没有该段时退回首段（任务开始前 HEAD）。
     */
    private boolean headUnchangedSince(AiTask prev, String headBefore) {
        if (headBefore == null || prev.getResultRef() == null) return false;
        String head = null;
        for (String part : prev.getResultRef().split("\\|")) {
            String p = part.trim();
            if (p.startsWith("head=")) head = p.substring(5).trim();
        }
        if (head == null || head.length() < 7) {
            String ref = prev.getResultRef();
            int i = ref.indexOf('|');
            head = (i > 0 ? ref.substring(0, i) : ref).trim();
        }
        return head.length() >= 7 && head.equals(headBefore);
    }

    private String clamp(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) + "\n…（已截断）" : s;
    }

    /** 把技术错误翻译成用户能看懂的说明；细节仍在执行日志中可查 */
    private String friendlyError(String msg) {
        String m = msg == null ? "" : msg;
        if (m.contains("Insufficient Balance") || m.contains("insufficient_balance")) {
            return "模型账户余额不足，请充值或换一个有余额的模型 Key 后重试";
        }
        if (m.contains("402")) return "模型账户余额不足或额度受限，请检查模型 Key 与账户余额后重试";
        if (m.contains("401") || m.contains("认证失败") || m.contains("Key 无效")) {
            return "模型 API Key 无效或已过期，请到「个人中心 → 我的模型 Key」重新配置后重试";
        }
        if (m.contains("Orca 执行超时") || m.contains("执行超时")) {
            return "任务执行超时，建议把任务拆小一些后重试";
        }
        if (m.contains("orca 退出码") || m.contains("无法启动 orca")) {
            return "智能体执行中断（常见原因：模型余额不足、Key 失效或网络异常），请检查后重试";
        }
        if (m.contains("GitLab Token") || m.contains("Token，无法提交")) {
            return "GitLab 凭据不可用，请到个人中心检查访问令牌后重试";
        }
        if (m.contains("冲突")) return m;   // 冲突提示本身就是白话
        if (m.contains("MCP") || m.contains("403")) {
            return "工具服务鉴权失败或暂不可用，请稍后重试；若持续失败请联系管理员";
        }
        if (m.trim().isEmpty()) return "执行失败，请重试；若持续失败请联系管理员查看执行日志";
        return m.length() > 120 ? "执行失败：" + m.substring(0, 120) + "…" : "执行失败：" + m;
    }

    /** 取消运行中的任务：置取消信号，执行器会在下个检查点终止 */
    public boolean cancelRunning(Long sessionId) {
        AtomicBoolean signal = runningSignals.get(sessionId);
        if (signal == null) return false;
        signal.set(true);
        return true;
    }

    private void finish(AiTask task, String status, String resultRef, String errorMsg, String resultText) {
        // 展示给用户的错误信息要白话化，技术细节只留在执行日志里
        if ("FAILED".equals(status) && errorMsg != null) {
            errorMsg = friendlyError(errorMsg);
        }
        // 任务落终态后，任何未决问题都不该再等待，统一收尾
        try {
            questionService.cancelByTask(task.getId(), status);
        } catch (Exception e) {
            log.debug("清理未决问题失败: {}", e.getMessage());
        }
        LambdaUpdateWrapper<AiTask> uw = new LambdaUpdateWrapper<AiTask>()
                .eq(AiTask::getId, task.getId())
                .set(AiTask::getStatus, status)
                .set(AiTask::getResultRef, resultRef)
                .set(AiTask::getErrorMsg, errorMsg)
                .set(AiTask::getFinishedAt, LocalDateTime.now());
        if (resultText != null) {
            uw.set(AiTask::getResultText, resultText);
        }
        if (task.getStartedAt() != null) {
            uw.set(AiTask::getDurationMs, java.time.Duration.between(task.getStartedAt(), LocalDateTime.now()).toMillis());
        }
        taskMapper.update(null, uw);
        sseService.pushStatus(task.getId(), task.getProjectId(), status);
        // 通知任务发起人（完成/失败/取消）
        if ("DONE".equals(status)) {
            notificationService.notify(task.getAssignerId(), "TASK_DONE", "任务完成 #" + task.getId(),
                    resultText == null ? null : clamp(resultText, 120), "/tasks?sessionId=" + task.getSessionId());
        } else if ("FAILED".equals(status) || "CANCELLED".equals(status)) {
            notificationService.notify(task.getAssignerId(), "TASK_FAILED",
                    ("CANCELLED".equals(status) ? "任务已取消 #" : "任务失败 #") + task.getId(),
                    errorMsg, "/tasks?sessionId=" + task.getSessionId());
        }
    }
}
