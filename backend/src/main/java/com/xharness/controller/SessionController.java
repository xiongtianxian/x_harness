package com.xharness.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.Result;
import com.xharness.dto.AgentBrief;
import com.xharness.dto.SessionCreateRequest;
import com.xharness.dto.TeamAgentRequest;
import com.xharness.entity.AgentSession;
import com.xharness.entity.AiTask;
import com.xharness.entity.TaskQuestion;
import com.xharness.security.AccessService;
import com.xharness.service.ContextUsageService;
import com.xharness.service.GitWorkspaceService;
import com.xharness.service.QuestionService;
import com.xharness.service.SessionService;
import com.xharness.service.SessionTeamService;
import com.xharness.service.TaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/sessions")
@RequiredArgsConstructor
public class SessionController {

    private final SessionService sessionService;
    private final SessionTeamService teamService;
    private final TaskService taskService;
    private final GitWorkspaceService gitWorkspace;
    private final AccessService access;
    private final QuestionService questionService;
    private final ContextUsageService contextUsageService;

    @GetMapping("/page")
    public Result<Page<AgentSession>> page(@RequestParam(required = false) String keyword,
                                           @RequestParam(defaultValue = "1") long current,
                                           @RequestParam(defaultValue = "10") long size,
                                           @RequestParam(defaultValue = "false") boolean includeClosed) {
        return Result.ok(sessionService.page(keyword, current, size, access.visibleProjectIds(), includeClosed));
    }

    /** 对话窗口左侧会话列表：带最后一条消息预览与智能体团队 */
    @GetMapping("/chat-list")
    public Result<List<AgentSession>> chatList(@RequestParam(required = false) String keyword,
                                               @RequestParam(required = false) Long projectId) {
        if (projectId != null) access.requireProject(projectId);
        return Result.ok(sessionService.chatList(keyword, access.visibleProjectIds(), projectId));
    }

    @GetMapping("/by-project/{projectId}")
    public Result<List<AgentSession>> byProject(@PathVariable Long projectId) {
        access.requireProject(projectId);
        return Result.ok(sessionService.listByProject(projectId));
    }

    @GetMapping("/{id}")
    public Result<AgentSession> detail(@PathVariable Long id) {
        AgentSession s = sessionService.getDetail(id);
        access.requireProject(s.getProjectId());
        return Result.ok(s);
    }

    /** 会话当前的智能体团队 */
    @GetMapping("/{id}/team")
    public Result<List<AgentBrief>> team(@PathVariable Long id) {
        access.requireProject(sessionService.get(id).getProjectId());
        return Result.ok(teamService.team(id, access.currentPersonId()));
    }

    /** 覆盖式更新会话团队（第一个为主控） */
    @PutMapping("/{id}/team")
    public Result<List<AgentBrief>> updateTeam(@PathVariable Long id, @RequestBody List<TeamAgentRequest> members) {
        access.requireProject(sessionService.get(id).getProjectId());
        return Result.ok(teamService.setTeam(id, members, access.currentPersonId()));
    }

    /** 会话内的对话消息（按时间正序） */
    @GetMapping("/{id}/messages")
    public Result<List<AiTask>> messages(@PathVariable Long id) {
        access.requireProject(sessionService.get(id).getProjectId());
        return Result.ok(taskService.listBySessionAsc(id));
    }

    /** 会话下所有未决问题：进入对话页时一次拉取，刷新/断线可恢复 */
    @GetMapping("/{id}/pending-questions")
    public Result<List<TaskQuestion>> pendingQuestions(@PathVariable Long id) {
        access.requireProject(sessionService.get(id).getProjectId());
        return Result.ok(questionService.pendingBySession(id));
    }

    /** 上下文用量估算：系统提示词/工具与MCP/对话消息/记忆/技能/项目上下文 六类占比 */
    @GetMapping("/{id}/context-usage")
    public Result<Map<String, Object>> contextUsage(@PathVariable Long id) {
        access.requireProject(sessionService.get(id).getProjectId());
        return Result.ok(contextUsageService.usage(id, access.currentPersonId()));
    }

    @PostMapping
    public Result<AgentSession> create(@RequestBody SessionCreateRequest req) {
        access.requireProject(req.getProjectId());
        return Result.ok(sessionService.create(req));
    }

    @PostMapping("/{id}/close")
    public Result<Void> close(@PathVariable Long id) {
        access.requireProject(sessionService.get(id).getProjectId());
        sessionService.close(id);
        return Result.ok();
    }

    /** 删除会话及其对话记录（个人分支与已推送代码保留） */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        access.requireProject(sessionService.get(id).getProjectId());
        sessionService.delete(id);
        return Result.ok();
    }

    /** 会话分支相对主干的合并状态（领先/落后提交数），提示用户及时线下合并 */
    @GetMapping("/{id}/merge-status")
    public Result<Map<String, Object>> mergeStatus(@PathVariable Long id) {
        AgentSession s = sessionService.get(id);
        access.requireProject(s.getProjectId());
        return Result.ok(gitWorkspace.mergeStatus(s, access.currentPersonId()));
    }
}
