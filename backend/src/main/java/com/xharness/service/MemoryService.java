package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.Memory;
import com.xharness.entity.MemoryAudit;
import com.xharness.entity.Project;
import com.xharness.mapper.MemoryAuditMapper;
import com.xharness.mapper.MemoryMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.security.AccessService;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 记忆管理：项目共识记忆 + 个人记忆 + 任务记忆。
 * <p>原则：记忆只是辅助上下文，与需求契约冲突时以契约为准；共享记忆必须经过审核。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {

    private static final List<String> CHANGE_WORDS = List.of("废弃", "取消", "不再", "移除", "替换", "改为", "禁止", "必须", "统一");

    private final MemoryMapper memoryMapper;
    private final MemoryAuditMapper auditMapper;
    private final ProjectMapper projectMapper;
    private final AccessService access;
    private final HarnessProperties props;
    private final NotificationService notificationService;
    private final ContractService contractService;
    private final MemoryConfigService configService;
    private final ObjectMapper mapper = new ObjectMapper();

    // ==================== 提案 ====================

    /** 提交记忆提案：项目记忆一律 PENDING；个人记忆手动新增直接生效、Agent 提交仍需本人审核 */
    public Memory proposal(Memory req, Long operatorId) {
        String type = req.getMemoryType() == null ? "" : req.getMemoryType().toUpperCase();
        if (!"PROJECT".equals(type) && !"PERSONAL".equals(type)) {
            throw new BizException("memoryType 只能是 PROJECT 或 PERSONAL（任务临时记忆请用 /memory/task 接口）");
        }
        if (!StringUtils.hasText(req.getTitle()) || !StringUtils.hasText(req.getContent())) {
            throw new BizException("标题和内容不能为空");
        }
        if (req.getTitle().length() > 120) throw new BizException("标题请控制在 120 字以内");
        if (req.getContent().length() > 2000) {
            throw new BizException("记忆只存一句话结论（≤2000 字），长文档请写入 docs/ 并用 refDoc 指向它");
        }
        Memory m = new Memory();
        m.setTenantId(1L);
        m.setUserId(operatorId);
        m.setMemoryType(type);
        m.setTitle(req.getTitle().trim());
        m.setContent(req.getContent());
        m.setRefDoc(StringUtils.hasText(req.getRefDoc()) ? req.getRefDoc().trim() : null);
        m.setTags(trimTags(req.getTags()));
        m.setSourceType(StringUtils.hasText(req.getSourceType()) ? req.getSourceType().toUpperCase() : "MANUAL");
        m.setSourceTaskId(req.getSourceTaskId());
        m.setVersion(1);
        m.setConflictFlag(0);
        m.setIsDeleted(0);

        if ("PROJECT".equals(type)) {
            if (req.getProjectId() == null) throw new BizException("项目记忆必须指定 projectId");
            if (!access.canAccess(operatorId, req.getProjectId())) {
                throw new BizException(403, "你不是该项目成员，不能提交项目记忆");
            }
            m.setProjectId(req.getProjectId());
            if (configService.autoApprove()) {
                // 自动审核开关：直接生效，但保留审计
                m.setStatus("APPROVED");
                applyConflictCheck(m);
            } else {
                m.setStatus("PENDING");
            }
        } else {
            // 个人记忆：Agent 提交走审核，人工新增直接生效
            m.setProjectId(null);
            m.setStatus("AGENT".equals(m.getSourceType()) ? "PENDING" : "APPROVED");
        }
        memoryMapper.insert(m);
        boolean auto = "PROJECT".equals(type) && "APPROVED".equals(m.getStatus());
        audit(m.getId(), operatorId, "CREATE", auto ? "自动审核通过（未开启人工审核）" : null, m);
        // 项目记忆待审核时通知项目负责人
        if ("PROJECT".equals(type) && "PENDING".equals(m.getStatus())) {
            Project project = projectMapper.selectById(m.getProjectId());
            if (project != null && project.getOwnerId() != null && !project.getOwnerId().equals(operatorId)) {
                notificationService.notify(project.getOwnerId(), "MEMORY_PENDING", "新的记忆提案待审核",
                        m.getTitle(), "/memory");
            }
        }
        return m;
    }

    /**
     * 任务成功后自动沉淀一条项目记忆：标题取任务标题，内容取结论摘要。
     * 已开启 autoApprove 时直接生效，否则进入待审核；同一任务只写一次。
     */
    public void captureFromTask(Long projectId, Long taskId, Long operatorId, String title, String content) {
        if (projectId == null || taskId == null || !StringUtils.hasText(content)) return;
        long exists = memoryMapper.selectCount(new LambdaQueryWrapper<Memory>()
                .eq(Memory::getSourceTaskId, taskId)
                .eq(Memory::getSourceType, "AGENT")
                .eq(Memory::getIsDeleted, 0));
        if (exists > 0) return;

        String t = StringUtils.hasText(title) ? title.trim() : "任务 #" + taskId + " 结论";
        if (t.length() > 120) t = t.substring(0, 120);
        String c = TaskService.sanitizeForDisplay(content);
        if (!StringUtils.hasText(c)) return;
        c = c.replaceAll("\\s+", " ").trim();
        // 保留更完整的结论（表关系、字段、join 路径等），供后续相近问题直接复用
        if (c.length() > 1800) c = c.substring(0, 1800) + "…";
        // 自动提取结论里的英文标识符（表名/类名）作为标签，提升召回命中率
        StringBuilder tags = new StringBuilder("任务结论");
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher tm = java.util.regex.Pattern
                .compile("[a-zA-Z_][a-zA-Z0-9_]{3,}").matcher(c);
        while (tm.find() && ids.size() < 5) ids.add(tm.group());
        if (!ids.isEmpty()) tags.append(",").append(String.join(",", ids));

        Memory m = new Memory();
        m.setTenantId(1L);
        m.setUserId(operatorId);
        m.setMemoryType("PROJECT");
        m.setProjectId(projectId);
        m.setTitle(t);
        m.setContent(c);
        m.setTags(tags.length() > 200 ? tags.substring(0, 200) : tags.toString());
        m.setSourceType("AGENT");
        m.setSourceTaskId(taskId);
        m.setVersion(1);
        m.setConflictFlag(0);
        m.setIsDeleted(0);
        m.setStatus(configService.autoApprove() ? "APPROVED" : "PENDING");
        if ("APPROVED".equals(m.getStatus())) applyConflictCheck(m);
        memoryMapper.insert(m);
        audit(m.getId(), operatorId, "CREATE",
                "APPROVED".equals(m.getStatus()) ? "任务完成后自动沉淀（自动审核开启）" : "任务完成后自动沉淀，待审核", m);
        if ("PENDING".equals(m.getStatus())) {
            Project project = projectMapper.selectById(projectId);
            if (project != null && project.getOwnerId() != null && !project.getOwnerId().equals(operatorId)) {
                notificationService.notify(project.getOwnerId(), "MEMORY_PENDING", "新的记忆提案待审核",
                        m.getTitle(), "/memory");
            }
        }
    }

    // ==================== 列表 / 详情 ====================

    public Page<Memory> page(String memoryType, Long projectId, String status, String tag, String keyword,
                             boolean conflictOnly, String sort, long current, long size, Long viewerId) {
        LambdaQueryWrapper<Memory> q = new LambdaQueryWrapper<>();
        q.eq(Memory::getIsDeleted, 0);
        if (StringUtils.hasText(memoryType)) {
            q.eq(Memory::getMemoryType, memoryType.toUpperCase());
        } else {
            q.ne(Memory::getMemoryType, "TASK");
        }
        if (projectId != null) q.eq(Memory::getProjectId, projectId);
        if (StringUtils.hasText(status)) q.eq(Memory::getStatus, status.toUpperCase());
        if (StringUtils.hasText(tag)) q.like(Memory::getTags, tag.trim());
        if (StringUtils.hasText(keyword)) {
            q.and(w -> w.like(Memory::getTitle, keyword.trim()).or().like(Memory::getContent, keyword.trim()));
        }
        if (conflictOnly) q.eq(Memory::getConflictFlag, 1);

        // 个人记忆只对本人可见（管理员也不能看别人的）
        if ("PERSONAL".equalsIgnoreCase(memoryType)) {
            q.eq(Memory::getUserId, viewerId);
        } else if (!access.isAdmin(viewerId)) {
            // 负责人与普通成员统一按「自己可见的项目」过滤；普通成员只能看已生效的
            List<Long> projectIds = access.visibleProjectIds();
            boolean leader = access.isLeader(viewerId);
            if (projectIds == null || projectIds.isEmpty()) {
                q.eq(Memory::getUserId, viewerId);
            } else {
                q.and(w -> w
                        .and(p -> {
                            p.eq(Memory::getMemoryType, "PROJECT").in(Memory::getProjectId, projectIds);
                            if (!leader) p.eq(Memory::getStatus, "APPROVED");
                        })
                        .or(o -> o.eq(Memory::getUserId, viewerId)));
            }
        }
        if ("recallAsc".equals(sort)) {
            // 冷门记忆优先，便于清理
            q.orderByAsc(Memory::getRecallCount).orderByDesc(Memory::getId);
        } else {
            q.orderByDesc(Memory::getCreatedAt).orderByDesc(Memory::getId);
        }
        return memoryMapper.selectPage(new Page<>(current, size), q);
    }

    /** 详情 + 版本链 */
    public Map<String, Object> detail(Long id, Long viewerId) {
        Memory m = get(id);
        if (!canRead(m, viewerId)) throw new BizException(403, "无权查看该记忆");
        List<Memory> versions = new ArrayList<>();
        Memory cur = m;
        int guard = 0;
        while (cur != null && guard++ < 10) {
            versions.add(cur);
            cur = cur.getPrevMemoryId() == null ? null : memoryMapper.selectById(cur.getPrevMemoryId());
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("memory", m);
        r.put("versions", versions);
        return r;
    }

    // ==================== 审核 / 编辑 / 失效 / 归档 ====================

    public void review(Long id, boolean approve, String remark, String title, String content, String tags, Long operatorId) {
        Memory m = get(id);
        requireReview(m, operatorId);
        if (!"PENDING".equals(m.getStatus())) throw new BizException("只有待审核的记忆可以审核");
        Memory before = copy(m);
        if (StringUtils.hasText(title)) m.setTitle(title.trim());
        if (StringUtils.hasText(content)) m.setContent(content);
        if (StringUtils.hasText(tags)) m.setTags(trimTags(tags));
        m.setStatus(approve ? "APPROVED" : "REJECTED");
        if (!approve) m.setRejectReason(remark);
        if (approve) applyConflictCheck(m);
        memoryMapper.updateById(m);
        audit(id, operatorId, approve ? "REVIEW_PASS" : "REVIEW_REJECT", remark, before);
        // 通知提交人审核结果
        if (m.getUserId() != null && !m.getUserId().equals(operatorId)) {
            notificationService.notify(m.getUserId(),
                    approve ? "MEMORY_APPROVED" : "MEMORY_REJECTED",
                    approve ? "记忆提案已通过" : "记忆提案被驳回",
                    approve ? m.getTitle() : (StringUtils.hasText(remark) ? remark : m.getTitle()),
                    "/memory");
        }
    }

    /** 编辑已生效记忆：新建版本，旧版本归档保留历史 */
    public Memory update(Long id, String title, String content, String tags, String refDoc, Long operatorId) {
        Memory old = get(id);
        requireReview(old, operatorId);
        if (!StringUtils.hasText(content)) throw new BizException("内容不能为空");
        if (content.length() > 2000) {
            throw new BizException("记忆只存一句话结论（≤2000 字），长文档请写入 docs/ 并用 refDoc 指向它");
        }
        Memory n = new Memory();
        n.setTenantId(old.getTenantId());
        n.setProjectId(old.getProjectId());
        n.setUserId(old.getUserId());
        n.setMemoryType(old.getMemoryType());
        n.setTitle(StringUtils.hasText(title) ? title.trim() : old.getTitle());
        n.setContent(content);
        n.setRefDoc(StringUtils.hasText(refDoc) ? refDoc.trim() : old.getRefDoc());
        n.setTags(StringUtils.hasText(tags) ? trimTags(tags) : old.getTags());
        n.setStatus("APPROVED");
        n.setSourceType("MANUAL");
        n.setVersion((old.getVersion() == null ? 1 : old.getVersion()) + 1);
        n.setPrevMemoryId(old.getId());
        n.setConflictFlag(0);
        n.setIsDeleted(0);
        applyConflictCheck(n);
        memoryMapper.insert(n);

        old.setStatus("ARCHIVED");
        memoryMapper.updateById(old);
        audit(old.getId(), operatorId, "EDIT", "编辑生成新版本 #" + n.getId(), old);
        audit(n.getId(), operatorId, "CREATE", "新版本 v" + n.getVersion(), n);
        return n;
    }

    public void markInvalid(Long id, String remark, Long operatorId) {
        changeStatus(id, "INVALID", "INVALID", remark, operatorId);
    }

    public void archive(Long id, String remark, Long operatorId) {
        changeStatus(id, "ARCHIVED", "ARCHIVE", remark, operatorId);
    }

    /**
     * 处理「疑似契约冲突」：人工核对后确认无误，清除冲突标记。
     * 没有这个动作时 conflict_flag 一旦置 1 就永远无法消除，冲突看板无法闭环。
     */
    public void resolveConflict(Long id, String remark, Long operatorId) {
        Memory m = get(id);
        requireReview(m, operatorId);
        if (!"PROJECT".equals(m.getMemoryType())) {
            throw new BizException("只有项目记忆才有契约冲突标记");
        }
        if (m.getConflictFlag() == null || m.getConflictFlag() != 1) {
            throw new BizException("该记忆没有待处理的冲突标记");
        }
        Memory before = copy(m);
        m.setConflictFlag(0);
        m.setConflictNote(StringUtils.hasText(remark) ? "人工核对：确实不冲突（" + remark + "）" : "人工核对：确实不冲突");
        memoryMapper.updateById(m);
        audit(id, operatorId, "CONFLICT_RESOLVED", remark, before);
    }

    /** 个人记忆删除（软删） */
    public void deletePersonal(Long id, Long operatorId) {
        Memory m = get(id);
        if (!"PERSONAL".equals(m.getMemoryType()) || !m.getUserId().equals(operatorId)) {
            throw new BizException(403, "只能删除自己的个人记忆");
        }
        m.setIsDeleted(1);
        memoryMapper.updateById(m);
    }

    private void changeStatus(Long id, String status, String action, String remark, Long operatorId) {
        Memory m = get(id);
        requireReview(m, operatorId);
        Memory before = copy(m);
        m.setStatus(status);
        if (StringUtils.hasText(remark)) m.setConflictNote(remark);
        memoryMapper.updateById(m);
        audit(id, operatorId, action, remark, before);
    }

    public List<MemoryAudit> audits(Long memoryId, Long viewerId) {
        Memory m = get(memoryId);
        if (!canRead(m, viewerId)) throw new BizException(403, "无权查看该记忆审计");
        return auditMapper.selectList(new LambdaQueryWrapper<MemoryAudit>()
                .eq(MemoryAudit::getMemoryId, memoryId)
                .orderByDesc(MemoryAudit::getId));
    }

    /** 记忆看板统计 */
    public Map<String, Object> stats(Long viewerId) {
        long pending;
        long approved;
        long conflict;
        if (access.isAdmin(viewerId)) {
            pending = countProjectMemory("PENDING", false, null);
            approved = countProjectMemory("APPROVED", false, null);
            conflict = countProjectMemory("APPROVED", true, null);
        } else if (access.isLeader(viewerId)) {
            List<Long> ids = access.visibleProjectIds();
            pending = countProjectMemory("PENDING", false, ids);
            approved = countProjectMemory("APPROVED", false, ids);
            conflict = countProjectMemory("APPROVED", true, ids);
        } else {
            pending = memoryMapper.selectCount(new LambdaQueryWrapper<Memory>()
                    .eq(Memory::getIsDeleted, 0).eq(Memory::getUserId, viewerId).eq(Memory::getStatus, "PENDING"));
            approved = countProjectMemory("APPROVED", false, access.visibleProjectIds());
            conflict = 0;
        }
        long personal = memoryMapper.selectCount(new LambdaQueryWrapper<Memory>()
                .eq(Memory::getIsDeleted, 0).eq(Memory::getMemoryType, "PERSONAL").eq(Memory::getUserId, viewerId));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("pending", pending);
        r.put("approved", approved);
        r.put("personal", personal);
        r.put("conflict", conflict);
        return r;
    }

    /** 项目记忆计数：projectIds 为 null 表示不限制；空集合直接返回 0 */
    private long countProjectMemory(String status, boolean conflictOnly, List<Long> projectIds) {
        if (projectIds != null && projectIds.isEmpty()) return 0;
        LambdaQueryWrapper<Memory> q = new LambdaQueryWrapper<Memory>()
                .eq(Memory::getIsDeleted, 0)
                .eq(Memory::getMemoryType, "PROJECT")
                .eq(Memory::getStatus, status);
        if (conflictOnly) q.eq(Memory::getConflictFlag, 1);
        if (projectIds != null) q.in(Memory::getProjectId, projectIds);
        return memoryMapper.selectCount(q);
    }

    // ==================== 检索 ====================

    /**
     * 记忆召回：项目已生效记忆 + （可选）本人个人记忆，关键词打分排序。
     * 纯 MySQL 实现，向量召回留待接入向量库后替换本方法内部实现。
     */
    public List<Map<String, Object>> retrieve(Long projectId, Long userId, String query, Integer topK,
                                              String tagsFilter, boolean includePersonal, Long viewerId) {
        if (projectId == null) throw new BizException("projectId 不能为空");
        if (!access.canAccess(viewerId, projectId)) {
            throw new BizException(403, "无权检索该项目的记忆");
        }
        int limit = topK == null ? configService.topK() : Math.max(1, Math.min(topK, 20));
        List<String> terms = termsOf(query);

        List<Memory> pool = new ArrayList<>();
        pool.addAll(searchPool(projectId, null, terms, tagsFilter));
        if (includePersonal && userId != null) {
            pool.addAll(searchPool(null, userId, terms, tagsFilter));
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Memory m : pool) {
            int score = score(m, terms);
            if (!terms.isEmpty() && score <= 0) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.getId());
            row.put("memoryType", m.getMemoryType());
            row.put("projectId", m.getProjectId());
            row.put("title", m.getTitle());
            row.put("content", TaskService.sanitizeForDisplay(m.getContent()));
            row.put("refDoc", m.getRefDoc());
            row.put("tags", m.getTags());
            row.put("sourceType", m.getSourceType());
            row.put("sourceTaskId", m.getSourceTaskId());
            row.put("version", m.getVersion());
            row.put("createdAt", m.getCreatedAt());
            row.put("score", score);
            out.add(row);
        }
        out.sort(Comparator.comparingInt((Map<String, Object> r) -> (int) r.get("score")).reversed());
        List<Map<String, Object>> page = out.size() > limit ? out.subList(0, limit) : out;
        bumpRecall(page.stream().map(r -> (Long) r.get("id")).toList());
        return page;
    }

    /**
     * 任务执行前召回（供 TaskDispatcher 注入 prompt）：项目记忆 + 发起人自己的个人记忆。
     * 只返回真正命中关键词的记忆——没有命中就不注入，避免把无关记忆塞进提示词白耗 token。
     */
    public List<Memory> recallForTask(Long projectId, Long userId, String query, int topK) {
        List<String> terms = termsOf(query);
        if (terms.isEmpty()) return List.of();
        List<Memory> pool = new ArrayList<>(searchPool(projectId, null, terms, null));
        if (userId != null) {
            pool.addAll(searchPool(null, userId, terms, null));
        }
        List<Memory> selected = pool.stream()
                .filter(m -> score(m, terms) > 0)
                .sorted(Comparator.comparingInt((Memory m) -> score(m, terms)).reversed())
                .limit(topK)
                .toList();
        // 历史记忆里可能残留 MCP 桥接日志/令牌，注入提示词前统一清洗；清洗后为空的丢弃
        List<Memory> cleaned = new ArrayList<>();
        for (Memory m : selected) {
            String clean = TaskService.sanitizeForDisplay(m.getContent());
            if (!StringUtils.hasText(clean)) continue;
            m.setContent(clean);
            cleaned.add(m);
        }
        bumpRecall(cleaned.stream().map(Memory::getId).toList());
        return cleaned;
    }

    /** 召回计数：用于识别冷门记忆，失败不影响主流程 */
    private void bumpRecall(List<Long> memoryIds) {
        if (memoryIds == null || memoryIds.isEmpty()) return;
        try {
            memoryMapper.update(null, new LambdaUpdateWrapper<Memory>()
                    .in(Memory::getId, memoryIds)
                    .setSql("recall_count = recall_count + 1")
                    .set(Memory::getLastRecalledAt, java.time.LocalDateTime.now()));
        } catch (Exception e) {
            log.debug("召回计数失败: {}", e.getMessage());
        }
    }

    private List<Memory> searchPool(Long projectId, Long personalUserId, List<String> terms, String tagsFilter) {
        LambdaQueryWrapper<Memory> q = new LambdaQueryWrapper<Memory>()
                .eq(Memory::getIsDeleted, 0)
                .eq(Memory::getStatus, "APPROVED");
        if (projectId != null) {
            q.eq(Memory::getMemoryType, "PROJECT").eq(Memory::getProjectId, projectId);
        } else {
            q.eq(Memory::getMemoryType, "PERSONAL").eq(Memory::getUserId, personalUserId);
        }
        if (StringUtils.hasText(tagsFilter)) q.like(Memory::getTags, tagsFilter.trim());
        if (!terms.isEmpty()) {
            q.and(w -> {
                for (int i = 0; i < terms.size(); i++) {
                    String t = terms.get(i);
                    if (i == 0) w.like(Memory::getTitle, t).or().like(Memory::getContent, t).or().like(Memory::getTags, t);
                    else w.or().like(Memory::getTitle, t).or().like(Memory::getContent, t).or().like(Memory::getTags, t);
                }
            });
        }
        q.orderByDesc(Memory::getId).last("limit 200");
        return memoryMapper.selectList(q);
    }

    // ==================== docs 粗校验（契约冲突） ====================

    /**
     * 粗校验：记忆含"废弃/取消/改为"等变更类规则词，且 docs 命中了记忆关键词时，
     * 标记为可能与契约冲突，提醒负责人核对。真正的契约比对需等契约模块接入。
     */
    private void applyConflictCheck(Memory m) {
        m.setConflictFlag(0);
        m.setConflictNote(null);
        if (!"PROJECT".equals(m.getMemoryType()) || m.getProjectId() == null) return;
        String text = (m.getTitle() == null ? "" : m.getTitle()) + "\n" + m.getContent();
        boolean hasChangeWord = CHANGE_WORDS.stream().anyMatch(text::contains);
        if (!hasChangeWord) return;

        Project project = projectMapper.selectById(m.getProjectId());
        if (project == null) return;
        // 优先与需求契约比对（唯一真值）；没有契约时回退 docs 粗校验
        String compareText = contractService.latestContent(m.getProjectId());
        boolean byContract = StringUtils.hasText(compareText);
        if (!byContract) compareText = readDocsText(project);
        if (!StringUtils.hasText(compareText)) return;

        List<String> keys = termsOf((m.getTags() == null ? "" : m.getTags().replace(',', ' ')) + " " + m.getTitle());
        List<String> hits = keys.stream().filter(compareText::contains).distinct().limit(3).toList();
        if (!hits.isEmpty()) {
            m.setConflictFlag(1);
            m.setConflictNote("记忆含变更类规则词，且" + (byContract ? "需求契约" : " docs 文档")
                    + "中命中关键词 [" + String.join(", ", hits) + "]，请核对后同步修正");
        }
    }

    /** 读取项目 docs 目录正文（取主干最新，最多 8 个文件 / 每文件 8KB） */
    private String readDocsText(Project project) {
        try {
            Path repo = Paths.get(GitWorkspaceService.workDirOf(props.getWorkspaceRoot(), project.getName())).resolve("repo");
            if (!Files.exists(repo.resolve(".git"))) return null;
            String branch = StringUtils.hasText(project.getDefaultBranch()) ? project.getDefaultBranch() : "main";
            String ref = git(repo, "rev-parse", "--verify", "origin/" + branch) != null ? "origin/" + branch : "HEAD";
            String docPath = StringUtils.hasText(project.getDocPath()) ? project.getDocPath() : "docs/";
            String list = git(repo, "ls-tree", "-r", "--name-only", ref, "--", docPath);
            if (!StringUtils.hasText(list)) return null;
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (String path : list.split("\\r?\\n")) {
                if (!StringUtils.hasText(path) || count++ >= 8) break;
                String content = git(repo, "show", ref + ":" + path);
                if (content != null) sb.append(content, 0, Math.min(content.length(), 8192)).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            log.debug("读取项目文档失败: {}", e.getMessage());
            return null;
        }
    }

    private String git(Path repo, String... args) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("git");
            cmd.add("-c");
            cmd.add("core.quotepath=false");
            cmd.addAll(Arrays.asList(args));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(repo.toFile());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
                out = sb.toString();
            }
            if (p.waitFor() != 0) return null;
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部工具 ====================

    public Memory get(Long id) {
        Memory m = memoryMapper.selectById(id);
        if (m == null || (m.getIsDeleted() != null && m.getIsDeleted() == 1)) throw new BizException("记忆不存在");
        return m;
    }

    private boolean canRead(Memory m, Long viewerId) {
        if (m.getUserId() != null && m.getUserId().equals(viewerId)) return true;
        if ("PERSONAL".equals(m.getMemoryType())) return false;
        if (access.isAdmin(viewerId)) return true;
        // 负责人也只看自己可见项目（参与 ∪ 创建）下的记忆
        if (access.isLeader(viewerId)) return inVisibleProject(viewerId, m.getProjectId());
        return "PROJECT".equals(m.getMemoryType())
                && "APPROVED".equals(m.getStatus())
                && access.canAccess(viewerId, m.getProjectId());
    }

    private void requireReview(Memory m, Long operatorId) {
        if ("PERSONAL".equals(m.getMemoryType())) {
            if (!m.getUserId().equals(operatorId)) throw new BizException(403, "只能操作自己的个人记忆");
            return;
        }
        if (access.isAdmin(operatorId)) return;
        if (access.isLeader(operatorId) && inVisibleProject(operatorId, m.getProjectId())) return;
        throw new BizException(403, "只能维护自己参与或创建项目的记忆");
    }

    /** 项目是否在当前用户可见范围内（memo 记忆权限收紧） */
    private boolean inVisibleProject(Long personId, Long projectId) {
        if (projectId == null) return false;
        List<Long> ids = access.visibleProjectIds();
        return ids != null && ids.contains(projectId);
    }

    private void audit(Long memoryId, Long operatorId, String action, String remark, Memory snapshot) {
        MemoryAudit a = new MemoryAudit();
        a.setMemoryId(memoryId);
        a.setOperatorUserId(operatorId);
        a.setAction(action);
        a.setRemark(remark);
        try {
            a.setSnapshot(mapper.writeValueAsString(snapshot));
        } catch (Exception e) {
            a.setSnapshot("{}");
        }
        auditMapper.insert(a);
    }

    private Memory copy(Memory m) {
        Memory c = new Memory();
        c.setId(m.getId());
        c.setTenantId(m.getTenantId());
        c.setProjectId(m.getProjectId());
        c.setUserId(m.getUserId());
        c.setMemoryType(m.getMemoryType());
        c.setTitle(m.getTitle());
        c.setContent(m.getContent());
        c.setRefDoc(m.getRefDoc());
        c.setTags(m.getTags());
        c.setStatus(m.getStatus());
        c.setSourceType(m.getSourceType());
        c.setSourceTaskId(m.getSourceTaskId());
        c.setVersion(m.getVersion());
        c.setPrevMemoryId(m.getPrevMemoryId());
        c.setRejectReason(m.getRejectReason());
        c.setConflictFlag(m.getConflictFlag());
        c.setConflictNote(m.getConflictNote());
        c.setIsDeleted(m.getIsDeleted());
        c.setCreatedAt(m.getCreatedAt());
        c.setUpdatedAt(m.getUpdatedAt());
        return c;
    }

    private String trimTags(String tags) {
        if (!StringUtils.hasText(tags)) return null;
        Set<String> set = new LinkedHashSet<>();
        for (String t : tags.split(",")) {
            String v = t.trim();
            if (!v.isEmpty()) set.add(v);
        }
        return set.isEmpty() ? null : String.join(",", set);
    }

    /** 检索词：按空白/标点切分，保留 2 字以上，最多 8 个 */
    /**
     * 关键词切分：英文/数字按词切；中文按标点切段后再生成 2~4 字片段。
     * 旧实现把整句中文当成一个 term，导致几乎永远匹配不上记忆（记忆召回形同虚设）。
     */
    private List<String> termsOf(String query) {
        if (!StringUtils.hasText(query)) return List.of();
        Set<String> terms = new LinkedHashSet<>();
        java.util.regex.Matcher en = java.util.regex.Pattern
                .compile("[a-zA-Z][a-zA-Z0-9_+#.\\-]{1,}").matcher(query);
        while (en.find()) terms.add(en.group());
        String zh = query.replaceAll("[a-zA-Z0-9_+#.\\-]+", " ");
        for (String seg : zh.split("[\\s,，。;；、:：!！?？()（）\\[\\]【】\"'“”‘’/]+")) {
            String t = seg.trim();
            if (t.length() < 2) continue;
            if (t.length() <= 4) {
                terms.add(t);
                continue;
            }
            for (int len = 2; len <= 4; len++) {
                for (int i = 0; i + len <= t.length(); i++) {
                    terms.add(t.substring(i, i + len));
                    if (terms.size() >= 60) return new ArrayList<>(terms);
                }
            }
        }
        if (terms.isEmpty() && query.trim().length() >= 2) terms.add(query.trim());
        return new ArrayList<>(terms);
    }

    private int score(Memory m, List<String> terms) {
        if (terms.isEmpty()) return 0;
        String title = m.getTitle() == null ? "" : m.getTitle();
        String content = m.getContent() == null ? "" : m.getContent();
        String tags = m.getTags() == null ? "" : m.getTags();
        int s = 0;
        for (String t : terms) {
            if (title.contains(t)) s += 3;
            if (tags.contains(t)) s += 2;
            if (content.contains(t)) s += 1;
        }
        return s;
    }
}
