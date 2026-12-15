package com.xharness.mcp;

import com.xharness.config.HarnessProperties;
import com.xharness.entity.AiTask;
import com.xharness.entity.McpSqlAudit;
import com.xharness.entity.Memory;
import com.xharness.entity.Project;
import com.xharness.mapper.AiTaskMapper;
import com.xharness.mapper.McpSqlAuditMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.service.GitWorkspaceService;
import com.xharness.service.KeystoreService;
import com.xharness.service.MemoryService;
import com.xharness.service.ProjectMapService;
import com.xharness.service.QuestionService;
import com.xharness.service.RecallService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * 内置 MCP Server 的协议处理：
 * - 平台只读工具：search_memory / search_docs / repo_map / get_schema / ask_user（任何项目都可用）
 * - 业务库工具：query / execute / list_tables（需项目开启 DB MCP，按 projectId 隔离，全程审计）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpServerService {

    private final ProjectMapper projectMapper;
    private final KeystoreService keystoreService;
    private final McpSqlAuditMapper auditMapper;
    private final QuestionService questionService;
    private final RecallService recallService;
    private final MemoryService memoryService;
    private final ProjectMapService projectMapService;
    private final AiTaskMapper taskMapper;
    private final HarnessProperties props;

    /** 返回 MCP tools/list 的工具定义 */
    public List<Map<String, Object>> tools(Long projectId) {
        List<Map<String, Object>> tools = new ArrayList<>();
        // 平台交互与只读检索能力：与业务库开关无关
        tools.add(askUserTool());
        tools.add(searchMemoryTool());
        tools.add(searchDocsTool());
        tools.add(repoMapTool());
        tools.add(getSchemaTool());
        Project p = projectMapper.selectById(projectId);
        if (p == null || p.getDbMcpEnabled() == null || p.getDbMcpEnabled() != 1) {
            return tools;
        }
        tools.add(tool("query", "执行 SQL 查询(SELECT)，返回结果集",
                Map.of("sql", Map.of("type", "string", "description", "要执行的 SELECT SQL"))));
        tools.add(tool("execute", "执行 SQL 写入(INSERT/UPDATE/DELETE)，返回影响行数",
                Map.of("sql", Map.of("type", "string", "description", "要执行的写 SQL"))));
        tools.add(tool("list_tables", "列出当前业务库的所有表", Map.of()));
        return tools;
    }

    private Map<String, Object> searchMemoryTool() {
        return tool("search_memory",
                "检索本项目历史任务结论与项目共识记忆（强/弱命中）。相似问题或追问业务规则/表关系前先查这个，"
                        + "命中可直接复用结论，不要重新全库检索。",
                Map.of("query", Map.of("type", "string", "description", "要查的问题或关键词（可含表名、中文业务名）")),
                List.of("query"));
    }

    private Map<String, Object> searchDocsTool() {
        return tool("search_docs",
                "在项目文档目录（以项目契约为准，未指明时为项目文档目录）中检索文档内容，返回 文件:行号: 命中片段。"
                        + "查业务规则、表关系、设计约定优先用它，而不是 Grep 全仓。",
                Map.of("query", Map.of("type", "string", "description", "要在文档里检索的关键词")),
                List.of("query"));
    }

    private Map<String, Object> repoMapTool() {
        return tool("repo_map",
                "返回项目地图：顶层目录、文档索引摘要、中文业务名到表/类的别名映射。不确定代码在哪时先看地图再定位。",
                Map.of(), List.of());
    }

    private Map<String, Object> getSchemaTool() {
        return tool("get_schema",
                "查看业务表结构（字段、类型、主键、注释）。优先于自己拼 information_schema 查询。",
                Map.of("table", Map.of("type", "string", "description", "表名（字母数字下划线）")),
                List.of("table"));
    }

    /** ask_user：Agent 不确定时让用户选择方案 */
    private Map<String, Object> askUserTool() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("question", Map.of("type", "string", "description", "一句话说清要决策什么"));
        props.put("options", Map.of("type", "array", "items", Map.of("type", "string"),
                "minItems", 2, "maxItems", 5, "description", "2~5 个可直接执行的候选方案"));
        props.put("recommended", Map.of("type", "integer", "description", "推荐项下标，从 0 开始"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("question", "options"));

        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", "ask_user");
        t.put("description", "当需求存在歧义、或存在多个合理方案且选择会显著影响结果时，停下来让用户选择。"
                + "能自行判断的细节不要打扰用户；提问时给出 2~5 个可执行选项并标注你的推荐。");
        t.put("inputSchema", schema);
        return t;
    }

    private Map<String, Object> tool(String name, String desc, Map<String, Object> props) {
        return tool(name, desc, props, props.containsKey("sql") ? List.of("sql") : List.of());
    }

    private Map<String, Object> tool(String name, String desc, Map<String, Object> props, List<String> required) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", name);
        t.put("description", desc);
        t.put("inputSchema", Map.of(
                "type", "object",
                "properties", props,
                "required", required));
        return t;
    }

    /** 调用工具：ask_user 返回异步结果（等待用户作答），其余同步返回 */
    public Object callTool(Long projectId, Long taskId, Long actorId, String name, Map<String, Object> args) {
        if ("ask_user".equals(name)) {
            return askUser(projectId, taskId, args);
        }
        Project p = projectMapper.selectById(projectId);
        if (p == null) throw new IllegalArgumentException("项目不存在");
        // 平台只读检索工具：不依赖业务库连接
        switch (name) {
            case "search_memory":
                return searchMemory(p, taskId, actorId, args);
            case "search_docs":
                return searchDocs(p, taskId, args);
            case "repo_map":
                return repoMap(p, taskId);
            case "get_schema":
                return getSchema(p, taskId, actorId, args);
            default:
                break;
        }
        if (p.getDbMcpEnabled() == null || p.getDbMcpEnabled() != 1) {
            throw new IllegalArgumentException("该项目未启用 MySQL MCP");
        }
        return switch (name) {
            case "query" -> query(p, taskId, actorId, String.valueOf(args.get("sql")));
            case "execute" -> execute(p, taskId, actorId, String.valueOf(args.get("sql")));
            case "list_tables" -> listTables(p, taskId, actorId);
            default -> throw new IllegalArgumentException("未知工具: " + name);
        };
    }

    // ==================== 平台只读检索工具 ====================

    /** 检索历史经验卡 + 项目共识记忆；命中直接可复用，避免重新全库检索 */
    private String searchMemory(Project p, Long taskId, Long actorId, Map<String, Object> args) {
        String query = str(args.get("query"));
        if (!StringUtils.hasText(query)) return "query 不能为空";
        StringBuilder sb = new StringBuilder();
        try {
            RecallService.RecallResult rr = recallService.recall(p.getId(), null, query, taskId);
            if (!rr.isEmpty()) {
                sb.append(recallService.buildPromptHint(rr));
            } else {
                sb.append("未命中历史经验。").append(rr.diagnostic());
            }
        } catch (Exception e) {
            sb.append("经验检索失败: ").append(e.getMessage());
        }
        try {
            List<Memory> memories = memoryService.recallForTask(p.getId(), actorId, query, 3);
            if (memories != null && !memories.isEmpty()) {
                StringBuilder memText = new StringBuilder();
                for (Memory m : memories) {
                    if (!StringUtils.hasText(m.getContent())) continue;
                    memText.append("\n- ").append(m.getTitle()).append("：").append(clip(m.getContent(), 300));
                    if (StringUtils.hasText(m.getRefDoc())) memText.append("（详见 ").append(m.getRefDoc()).append("）");
                }
                if (memText.length() > 0) sb.append("\n\n【项目共识记忆】").append(memText);
            }
        } catch (Exception e) {
            log.debug("共识记忆检索失败（忽略）: {}", e.getMessage());
        }
        return sb.length() == 0 ? "未找到相关历史经验或记忆" : sb.toString();
    }

    /** 在项目文档目录检索关键词，返回 文件:行号: 片段（最多 20 条） */
    private String searchDocs(Project p, Long taskId, Map<String, Object> args) {
        String query = str(args.get("query"));
        if (!StringUtils.hasText(query)) return "query 不能为空";
        Path root = taskRoot(p, taskId);
        if (root == null) return "无法定位项目工作目录（worktree 不存在）";
        String docPath = projectMapService.resolveDocPath(p, root.toString());
        Path dir = root.resolve(docPath);
        if (!Files.isDirectory(dir)) return "文档目录不存在: " + docPath;
        String needle = query.toLowerCase();
        List<String> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir, 3)) {
            List<Path> files = walk.filter(Files::isRegularFile).sorted().toList();
            for (Path f : files) {
                if (out.size() >= 20) break;
                try {
                    if (Files.size(f) > 2_000_000) continue;
                    String rel = root.relativize(f).toString().replace('\\', '/');
                    boolean nameHit = rel.toLowerCase().contains(needle);
                    List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size() && out.size() < 20; i++) {
                        String line = lines.get(i);
                        if (line.toLowerCase().contains(needle) || (nameHit && i == 0)) {
                            out.add(rel + ":" + (i + 1) + ": " + clip(line.trim(), 160));
                            break;
                        }
                    }
                } catch (Exception ignore) {
                    // 单个文件读失败不影响其他文件
                }
            }
        } catch (Exception e) {
            return "文档检索失败: " + e.getMessage();
        }
        return out.isEmpty()
                ? "文档目录 " + docPath + " 下没有匹配「" + query + "」的内容（可换关键词，或看文档索引确认文件名）"
                : String.join("\n", out);
    }

    /** 项目地图：顶层目录 + 文档索引摘要 + 实体别名 */
    private String repoMap(Project p, Long taskId) {
        Path root = taskRoot(p, taskId);
        if (root == null) return "无法定位项目工作目录（worktree 不存在）";
        String map = projectMapService.build(p, root.toString());
        return StringUtils.hasText(map) ? map : "项目地图为空（目录不可读）";
    }

    /** 表结构：优先查业务库 information_schema；未启用 DB MCP 时给出替代建议 */
    private String getSchema(Project p, Long taskId, Long actorId, Map<String, Object> args) {
        String table = str(args.get("table")).trim();
        if (!table.matches("[A-Za-z0-9_]+")) return "table 参数只能是表名（字母、数字、下划线）";
        if (p.getDbMcpEnabled() == null || p.getDbMcpEnabled() != 1) {
            return "项目未启用 MySQL MCP，无法读取表结构；请查看实体类 @TableName(\"" + table
                    + "\") 或使用 search_docs 查文档。";
        }
        String sql = "SELECT column_name, column_type, column_key, column_comment FROM information_schema.columns"
                + " WHERE table_schema = DATABASE() AND table_name = '" + table + "' ORDER BY ordinal_position";
        return query(p, taskId, actorId, sql);
    }

    /** 定位任务工作目录：优先 task 的 worktree，其次项目 repo 目录 */
    private Path taskRoot(Project p, Long taskId) {
        try {
            if (taskId != null) {
                AiTask t = taskMapper.selectById(taskId);
                if (t != null && StringUtils.hasText(t.getWorktreePath())) {
                    Path w = Paths.get(t.getWorktreePath());
                    if (Files.isDirectory(w)) return w;
                }
            }
        } catch (Exception e) {
            log.debug("读取任务 worktree 失败: {}", e.getMessage());
        }
        try {
            Path repo = Paths.get(GitWorkspaceService.workDirOf(props.getWorkspaceRoot(), p.getName())).resolve("repo");
            if (Files.isDirectory(repo)) return repo;
        } catch (Exception e) {
            log.debug("定位项目 repo 失败: {}", e.getMessage());
        }
        return null;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private String clip(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    /** 向用户提问并挂起；用户作答/超时后返回给模型的文本 */
    private CompletableFuture<String> askUser(Long projectId, Long taskId, Map<String, Object> args) {
        String question = args.get("question") == null ? "" : String.valueOf(args.get("question")).trim();
        List<String> options = new ArrayList<>();
        Object raw = args.get("options");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && StringUtils.hasText(String.valueOf(o))) options.add(String.valueOf(o));
            }
        }
        Integer recommended = null;
        Object rec = args.get("recommended");
        if (rec instanceof Number n) recommended = n.intValue();
        if (!StringUtils.hasText(question) || options.size() < 2) {
            return CompletableFuture.completedFuture(
                    "提问参数不合法：question 必填，options 至少 2 项。请修正后重试，或自行判断继续。");
        }
        if (options.size() > 5) options = options.subList(0, 5);
        return questionService.askAsync(projectId, taskId, null, null, question, options, recommended)
                .thenApply(QuestionService.AskResult::getText);
    }

    private Connection conn(Project p) throws SQLException {
        String password = keystoreService.get(p.getDbCredRef());
        return DriverManager.getConnection(p.getDbUrl(), p.getDbUser(), password == null ? "" : password);
    }

    private String query(Project p, Long taskId, Long actorId, String sql) {
        long start = System.currentTimeMillis();
        boolean ok = true;
        String err = null;
        StringBuilder out = new StringBuilder();
        int rows = 0;
        try (Connection c = conn(p); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData md = rs.getMetaData();
            int cols = md.getColumnCount();
            List<String> header = new ArrayList<>();
            for (int i = 1; i <= cols; i++) header.add(md.getColumnLabel(i));
            out.append(String.join(" | ", header)).append('\n');
            while (rs.next()) {
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= cols; i++) row.add(String.valueOf(rs.getObject(i)));
                out.append(String.join(" | ", row)).append('\n');
                rows++;
            }
        } catch (Exception e) {
            ok = false;
            err = truncate(e.getMessage());
            out.append("查询失败: ").append(err);
        }
        audit(p.getId(), taskId, actorId, sql, rows, ok, err);
        log.debug("MCP query 耗时 {}ms, {} 行", System.currentTimeMillis() - start, rows);
        return out.toString();
    }

    private String execute(Project p, Long taskId, Long actorId, String sql) {
        long start = System.currentTimeMillis();
        boolean ok = true;
        String err = null;
        int affected = 0;
        String out;
        try (Connection c = conn(p); Statement st = c.createStatement()) {
            affected = st.executeUpdate(sql);
            out = "执行成功，影响行数: " + affected;
        } catch (Exception e) {
            ok = false;
            err = truncate(e.getMessage());
            out = "执行失败: " + err;
        }
        audit(p.getId(), taskId, actorId, sql, affected, ok, err);
        log.debug("MCP execute 耗时 {}ms, 影响 {} 行", System.currentTimeMillis() - start, affected);
        return out;
    }

    private String listTables(Project p, Long taskId, Long actorId) {
        return query(p, taskId, actorId,
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() ORDER BY table_name");
    }

    private void audit(Long projectId, Long taskId, Long actorId, String sql,
                       int rows, boolean ok, String err) {
        McpSqlAudit a = new McpSqlAudit();
        a.setProjectId(projectId);
        a.setTaskId(taskId);
        a.setActorId(actorId);
        a.setSqlText(truncate(sql));
        a.setAffectedRows(rows);
        a.setSuccess(ok ? 1 : 0);
        a.setErrorMsg(err);
        try {
            auditMapper.insert(a);
        } catch (Exception e) {
            log.warn("MCP 审计日志写入失败: {}", e.getMessage());
        }
    }

    private String truncate(String s) {
        if (s == null) return null;
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
