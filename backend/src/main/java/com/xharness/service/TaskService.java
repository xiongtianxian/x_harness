package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.BizException;
import com.xharness.dto.TaskCreateRequest;
import com.xharness.entity.*;
import com.xharness.mapper.*;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class TaskService {

    private final AiTaskMapper taskMapper;
    private final TaskLogMapper taskLogMapper;
    private final PersonMapper personMapper;
    private final ProjectMapper projectMapper;
    private final ProjectMemberMapper memberMapper;
    private final TaskAgentRunMapper runMapper;
    private final SessionService sessionService;
    private final SessionTeamService teamService;
    private final AccessService access;
    private final FileService fileService;
    private final ProjectMapService projectMapService;

    public List<AiTask> listBySession(Long sessionId) {
        List<AiTask> list = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getSessionId, sessionId)
                .orderByDesc(AiTask::getId));
        enrichChat(list);
        return list;
    }

    /** 对话流展示：按时间正序 */
    public List<AiTask> listBySessionAsc(Long sessionId) {
        List<AiTask> list = taskMapper.selectList(new LambdaQueryWrapper<AiTask>()
                .eq(AiTask::getSessionId, sessionId)
                .orderByAsc(AiTask::getId));
        enrichChat(list);
        return list;
    }

    /** 对话流需要：参战智能体 + 每个智能体的执行阶段 + 附件 */
    private void enrichChat(List<AiTask> list) {
        enrich(list);
        for (AiTask t : list) {
            t.setAgents(teamService.briefsOf(t.getAgentIds(), t.getAssignerId()));
            t.setRuns(runMapper.selectList(new LambdaQueryWrapper<TaskAgentRun>()
                    .eq(TaskAgentRun::getTaskId, t.getId())
                    .orderByAsc(TaskAgentRun::getOrd)
                    .orderByAsc(TaskAgentRun::getId)));
            List<TaskFile> files = fileService.filesOf(t.getId());
            // 服务器存储路径不下发给前端
            files.forEach(f -> f.setPath(null));
            t.setFiles(files);
            // 历史消息里可能残留旧的 mcp-remote 调试日志，展示前统一清洗
            t.setResultText(sanitizeForDisplay(t.getResultText()));
        }
    }

    /** 清洗展示文本：去掉 MCP 桥接日志、node 栈、令牌等基础设施噪声（经验卡/记忆沉淀前同样使用） */
    public static String sanitizeForDisplay(String s) {
        if (s == null || s.isEmpty()) return s;
        StringBuilder sb = new StringBuilder();
        for (String line : s.split("\n")) {
            String t = line.trim();
            if (t.matches("^\\[\\d+\\].*")) continue;
            if (t.startsWith("at ")) continue;
            if (t.matches("^(code|data|stack|name|message|status|statusText|text|path):.*$")) continue;
            if (t.equals("{") || t.equals("}") || t.equals("},") || t.equals("],") || t.equals("]")) continue;
            if (t.contains("mcp-remote") || t.contains("SdkHttpError")
                    || t.contains("CLIENT_HTTP_NOT_IMPLEMENTED") || t.contains("StreamableHTTPClientTransport")) continue;
            if (t.contains("token=eyJ") || t.contains("Bearer eyJ")) continue;
            sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    public Page<AiTask> page(Long projectId, String status, long current, long size) {
        return page(projectId, status, current, size, null);
    }

    /** visibleIds 为 null 表示不限制（管理员） */
    public Page<AiTask> page(Long projectId, String status, long current, long size, List<Long> visibleIds) {
        LambdaQueryWrapper<AiTask> q = new LambdaQueryWrapper<>();
        q.eq(projectId != null, AiTask::getProjectId, projectId);
        q.eq(status != null && !status.isBlank(), AiTask::getStatus, status);
        if (visibleIds != null) {
            if (visibleIds.isEmpty()) return new Page<>(current, size);
            q.in(AiTask::getProjectId, visibleIds);
        }
        q.orderByDesc(AiTask::getId);
        Page<AiTask> page = taskMapper.selectPage(new Page<>(current, size), q);
        enrich(page.getRecords());
        return page;
    }

    private void enrich(List<AiTask> list) {
        for (AiTask t : list) {
            Person assignee = personMapper.selectById(t.getAssigneeId());
            if (assignee != null) t.setAssigneeName(assignee.getName());
            Person assigner = personMapper.selectById(t.getAssignerId());
            if (assigner != null) t.setAssignerName(assigner.getName());
            Project project = projectMapper.selectById(t.getProjectId());
            if (project != null) t.setProjectName(project.getName());
        }
    }

    public AiTask get(Long id) {
        AiTask t = taskMapper.selectById(id);
        if (t == null) throw new BizException("任务不存在");
        return t;
    }

    /** 真实员工指派任务（含业务校验） */
    public AiTask create(Long assignerId, TaskCreateRequest req) {
        AgentSession session = sessionService.get(req.getSessionId());
        if (!"ACTIVE".equals(session.getStatus())) {
            throw new BizException("会话已关闭");
        }
        // 指派人必须是项目成员（管理员豁免）
        if (!access.isAdmin(assignerId)) {
            requireMember(session.getProjectId(), assignerId, "指派人不是该项目成员");
        }
        // 执行人可以是真实员工（默认选自己）或虚拟员工，但必须是项目成员
        Person assignee = personMapper.selectById(session.getPersonId());
        if (assignee == null) throw new BizException("会话执行人不存在");
        requireMember(session.getProjectId(), assignee.getId(), "执行人不是该项目成员");

        AiTask task = newTask(session, assignerId, req.getPrompt());
        // 本轮参战智能体：优先用消息里选的，否则用会话团队
        List<Long> agentIds = req.getAgentIds() == null ? List.of()
                : req.getAgentIds().stream().filter(Objects::nonNull).distinct().toList();
        if (!agentIds.isEmpty()) {
            for (Long agentId : agentIds) {
                // 可见性按会话主人判断：会话团队里配置的智能体不因换人派单而失效
                if (teamService.brief(agentId, session.getPersonId(), assignerId) == null) {
                    throw new BizException("智能体不存在、已停用，或不属于该会话团队: " + agentId);
                }
            }
        }
        List<com.xharness.dto.AgentBrief> team = teamService.resolve(session.getId(),
                agentIds.isEmpty() ? null : agentIds.stream().map(String::valueOf).collect(Collectors.joining(",")),
                assignerId);
        if (team.isEmpty()) throw new BizException("会话未绑定智能体，请先在会话设置里选择智能体");
        task.setAgentIds(team.stream().map(a -> String.valueOf(a.getId())).collect(Collectors.joining(",")));
        task.setCollabMode(team.size() > 1 ? "TEAM" : "SINGLE");
        task.setTitle(shortTitle(req.getPrompt()));
        taskMapper.insert(task);
        // 附件绑定到本次任务：执行时复制进工作区，供 Agent 读取
        fileService.bindToTask(task.getId(), req.getFileIds(), assignerId, session.getProjectId());
        return task;
    }

    private String shortTitle(String prompt) {
        if (prompt == null) return "";
        String s = prompt.replaceAll("\\s+", " ").trim();
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    private AiTask newTask(AgentSession session, Long assignerId, String prompt) {
        AiTask task = new AiTask();
        task.setSessionId(session.getId());
        task.setProjectId(session.getProjectId());
        task.setAssignerId(assignerId);
        task.setAssigneeId(session.getPersonId());
        task.setPrompt(prompt);
        task.setStatus("QUEUED");
        task.setBranchName(session.getBranchName());
        task.setVersion(0);
        return task;
    }

    /** 重试失败/取消的任务：重置为 QUEUED，开启新一轮尝试并清理上一轮未完成的阶段 */
    public AiTask retry(Long id) {
        AiTask t = get(id);
        if (!"FAILED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus())) {
            throw new BizException("只有失败或已取消的任务可以重试");
        }
        int nextVersion = (t.getVersion() == null ? 0 : t.getVersion()) + 1;
        LambdaUpdateWrapper<AiTask> uw = new LambdaUpdateWrapper<AiTask>()
                .eq(AiTask::getId, id)
                .set(AiTask::getStatus, "QUEUED")
                .set(AiTask::getErrorMsg, null)
                .set(AiTask::getResultRef, null)
                .set(AiTask::getResultText, null)
                .set(AiTask::getVersion, nextVersion)
                .set(AiTask::getStartedAt, null)
                .set(AiTask::getFinishedAt, null)
                .set(AiTask::getDurationMs, null);
        taskMapper.update(null, uw);
        // 上一轮被中断的 RUNNING 阶段置为 FAILED，避免前端永远转圈
        runMapper.update(null, new LambdaUpdateWrapper<TaskAgentRun>()
                .eq(TaskAgentRun::getTaskId, id)
                .eq(TaskAgentRun::getStatus, "RUNNING")
                .set(TaskAgentRun::getStatus, "FAILED")
                .set(TaskAgentRun::getErrorMsg, "任务重试，上一轮执行已中断")
                .set(TaskAgentRun::getFinishedAt, java.time.LocalDateTime.now()));
        return get(id);
    }

    public List<TaskLog> logs(Long taskId) {
        return taskLogMapper.selectList(new LambdaQueryWrapper<TaskLog>()
                .eq(TaskLog::getTaskId, taskId)
                .orderByAsc(TaskLog::getId));
    }

    public void cancel(Long id) {
        AiTask t = get(id);
        if (!"QUEUED".equals(t.getStatus()) && !"RUNNING".equals(t.getStatus())) {
            throw new BizException("只有排队中或运行中的任务可以取消");
        }
        if ("RUNNING".equals(t.getStatus())) {
            // 由调度器置取消信号，实际状态在执行线程结束时更新为 CANCELLED
            t.setStatus("CANCELLED");
            t.setErrorMsg("任务被取消");
            t.setFinishedAt(java.time.LocalDateTime.now());
            taskMapper.updateById(t);
            return;
        }
        t.setStatus("CANCELLED");
        taskMapper.updateById(t);
    }

    /** 校验人员是项目成员 */
    private void requireMember(Long projectId, Long personId, String msg) {
        Long count = memberMapper.selectCount(new LambdaQueryWrapper<ProjectMember>()
                .eq(ProjectMember::getProjectId, projectId)
                .eq(ProjectMember::getPersonId, personId));
        if (count == null || count == 0) throw new BizException(msg);
    }

    /** 组装 prompt：文档清单取自当前 worktree 实际文件，保证与执行时代码一致（文档即上下文） */
    public String buildPrompt(Project project, String userPrompt, String worktree, List<Memory> memories, String contract) {
        String docPath = projectMapService.resolveDocPath(project, worktree);
        StringBuilder sb = new StringBuilder();
        sb.append("当前项目: ").append(project.getName()).append("\n");
        sb.append("项目文档目录: ").append(docPath).append("\n");
        if (contract != null && !contract.isBlank()) {
            sb.append("\n项目需求契约（业务唯一真值，记忆/文档与之冲突时以契约为准）：\n")
                    .append(contract.length() > 6000
                            ? contract.substring(0, 6000) + "\n…（契约过长已截断，完整内容见项目「契约」）"
                            : contract)
                    .append("\n");
        }

        List<String> docs = listDocs(worktree, docPath);
        if (!docs.isEmpty()) {
            sb.append("以下是当前分支已有的项目文档（请先阅读，保持团队上下文一致）:\n");
            docs.forEach(d -> sb.append("  - ").append(d).append("\n"));
        } else {
            sb.append("项目暂无沉淀文档，请先阅读仓库 ").append(docPath).append(" 目录下现有文件。\n");
        }
        sb.append("文档约定：设计、决策、接口约定等结论请写入 ").append(docPath)
                .append("，并同步更新 ").append(docPath).append("INDEX.md")
                .append("（项目上下文入口：列出已有文档路径 + 一句话摘要），供后续任务和其他人复用。\n");

        // 项目地图：顶层目录 + 文档索引摘要 + 实体别名，先给模型一张低成本索引，避免盲扫全仓
        String map = projectMapService.build(project, worktree);
        if (map != null && !map.isBlank()) sb.append(map);

        // 检索策略：先地图/经验/文档，再索引式检索代码（工具即策略）
        sb.append("\n【检索策略（必须遵守）】\n")
                .append("1. 先地图/经验/文档，后代码：先看上面的【项目地图】确定模块；历史结论用 MCP 工具 search_memory 查，")
                .append("文档用 search_docs 查（位置以项目契约中的约定为准，契约未指明时用 ").append(docPath).append("），")
                .append("模块职责用 repo_map，表结构用 get_schema 或实体类 @TableName。")
                .append("文档已写明的表关系、取数口径、模板 SQL 直接复用，不要从 Controller 逐层反推。\n")
                .append("2. 索引式检索：Grep 必须带 path/include 限定到模块或目录，不要从仓库根目录全量扫；")
                .append("Read 只读命中区间（offset/limit），不要整文件通读大文件。")
                .append("若工具返回「搜索不完整：已达扫描/结果预算」之类提示，说明范围太宽——改用更窄的 path/include 再搜一次，")
                .append("不要原样重试，也不要据此断定「没有匹配」。\n")
                .append("3. 表结构优先看文档与实体类：@TableName + 字段列表就是最便宜的 schema；")
                .append("文档与实体都缺失时才用 get_schema / query 连库查元数据，且一次查清，不要反复查。\n")
                .append("4. 并行检索：互不依赖的读取/搜索放在同一轮并行执行，减少串行轮次。\n")
                .append("5. 复问增量：若【可复用历史结论】或 search_memory 已覆盖本次问题，直接据此回答并注明依据，")
                .append("不要重新检索已查看过的文件与表；只补结论缺失的证据。\n")
                .append("6. 工具预算：工具调用/搜索/读取均有上限，同一查询不要重复执行；收到收敛提示时立即停止扩大检索，")
                .append("基于已确认证据给出结论，并把未确认事项列成「待确认」。\n")
                .append("7. 以上策略与角色设定冲突时，以本策略为准。\n");

        // 记忆只是即时召回线索，不替代文档；冲突时以契约为准
        if (memories != null && !memories.isEmpty()) {
            sb.append("\n以下为项目历史参考记忆（仅作辅助线索，若与需求契约或 ").append(docPath)
                    .append(" 文档冲突，以契约为准，记忆不具约束力）：\n");
            for (Memory m : memories) {
                sb.append("  - [").append(m.getTags() == null ? "记忆" : m.getTags()).append("] ")
                        .append(m.getTitle()).append("：").append(snippet(m.getContent()));
                if (m.getRefDoc() != null && !m.getRefDoc().isBlank()) {
                    sb.append("（详见 ").append(m.getRefDoc()).append("）");
                }
                sb.append('\n');
            }
        }

        sb.append("\n记忆提案：若本次发现值得长期复用的业务规则或踩坑结论，可调用 ")
                .append("POST $HARNESS_API_BASE/memory/proposal（Header: Authorization: Bearer $HARNESS_API_TOKEN），")
                .append("body 形如 {\"memoryType\":\"PROJECT\",\"projectId\":").append(project.getId())
                .append(",\"title\":\"一句话结论\",\"content\":\"简短说明（≤2000字）\",\"tags\":\"架构,权限\",\"refDoc\":\"")
                .append(docPath).append("xxx.md\"}。")
                .append("记忆只存简短结论并用 refDoc 指向文档，不要把文档正文复制进记忆；提交后为 PENDING，需负责人审核。\n");

        sb.append("【先问再做】遇到需求歧义、或存在多个合理方案且选择会显著影响结果时，必须调用 ask_user 工具"
                + "让用户选择，不要自行假设；能自行判断的细节不要打扰用户。提问时给出 2~5 个可执行选项，"
                + "并标注你的推荐项。\n")
                .append("严禁把「需要用户拍板的问题」写成正文里的问答清单然后结束本轮——那样用户无法确认，"
                        + "任务会空跑。凡是需要用户决定的，必须先调用 ask_user 暂停等待答复，拿到答复后再继续产出。\n\n");
        sb.append("任务要求:\n");
        sb.append(userPrompt);
        return sb.toString();
    }

    private String snippet(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= 200 ? t : t.substring(0, 200) + "…";
    }

    /** 任务完成后，本次任务在文档目录下改动的文件（以 Git 为唯一真相，不再维护索引表） */
    public List<String> changedDocs(Project project, String worktree, String headBeforeCommit) {
        String docPath = docPathOf(project);
        return gitChangedFiles(worktree, headBeforeCommit).stream()
                .filter(p -> p.startsWith(docPath) || p.contains("/" + docPath))
                .sorted()
                .toList();
    }

    /** 项目文档目录统一成 `xxx/` 形式 */
    public String docPathOf(Project project) {
        String d = project.getDocPath() == null ? "" : project.getDocPath().trim();
        if (d.isEmpty()) return "docs/";
        while (d.startsWith("/")) d = d.substring(1);
        return d.endsWith("/") ? d : d + "/";
    }

    /** 当前 worktree 里实际存在的文档（含未提交新增），列表与实际代码树一致 */
    private List<String> listDocs(String worktree, String docPath) {
        try {
            ProcessBuilder pb = new ProcessBuilder("git", "-c", "core.quotepath=false",
                    "ls-files", "--cached", "--others", "--exclude-standard", "--", docPath);
            pb.directory(new File(worktree));
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            p.waitFor();
            return Arrays.stream(out.split("\\r?\\n"))
                    .map(String::trim).filter(s -> !s.isEmpty()).distinct().sorted().toList();
        } catch (Exception e) {
            log.debug("读取文档清单失败: {}", e.getMessage());
            return List.of();
        }
    }

    /** 读取 worktree 中所有被 git 跟踪且有变更的文件（含已提交与未提交） */
    private List<String> gitChangedFiles(String worktree, String headBeforeCommit) {
        Set<String> files = new LinkedHashSet<>();
        // 本条任务的提交区间：任务开始前的 HEAD → 现在。没有新提交时这里自然是空，
        // 不会把上一个任务的文档误算成本次产出。
        String range = (headBeforeCommit != null && !headBeforeCommit.isBlank())
                ? headBeforeCommit + "..HEAD"
                : "HEAD~1..HEAD";
        for (String[] cmd : new String[][]{
                {"git", "-c", "core.quotepath=false", "diff", "--name-only", range},   // 本次任务的提交
                {"git", "-c", "core.quotepath=false", "diff", "--name-only", "HEAD"},  // 未提交
                {"git", "-c", "core.quotepath=false", "ls-files", "--others", "--exclude-standard"} // 新增未跟踪
        }) {
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(new File(worktree));
                pb.redirectErrorStream(true);
                Process p = pb.start();
                String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                p.waitFor();
                Arrays.stream(out.split("\\r?\\n")).map(String::trim).filter(s -> !s.isEmpty()).forEach(files::add);
            } catch (Exception e) {
                log.debug("git 变更扫描失败 {}: {}", String.join(" ", cmd), e.getMessage());
            }
        }
        return new ArrayList<>(files);
    }
}
