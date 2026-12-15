package com.xharness.mcp;

import com.xharness.entity.McpSqlAudit;
import com.xharness.entity.Project;
import com.xharness.mapper.McpSqlAuditMapper;
import com.xharness.mapper.ProjectMapper;
import com.xharness.service.KeystoreService;
import com.xharness.service.QuestionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * 内置 MySQL MCP Server 的协议处理与 SQL 执行。
 * 按 projectId 隔离取对应业务库配置，支持读写，全程审计。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpServerService {

    private final ProjectMapper projectMapper;
    private final KeystoreService keystoreService;
    private final McpSqlAuditMapper auditMapper;
    private final QuestionService questionService;

    /** 返回 MCP tools/list 的工具定义 */
    public List<Map<String, Object>> tools(Long projectId) {
        List<Map<String, Object>> tools = new ArrayList<>();
        // 平台交互能力：与业务库开关无关，任何项目都可向用户提问
        tools.add(askUserTool());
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
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", name);
        t.put("description", desc);
        t.put("inputSchema", Map.of(
                "type", "object",
                "properties", props,
                "required", props.containsKey("sql") ? List.of("sql") : List.of()));
        return t;
    }

    /** 调用工具：ask_user 返回异步结果（等待用户作答），其余同步返回 */
    public Object callTool(Long projectId, Long taskId, Long actorId, String name, Map<String, Object> args) {
        if ("ask_user".equals(name)) {
            return askUser(projectId, taskId, args);
        }
        Project p = projectMapper.selectById(projectId);
        if (p == null) throw new IllegalArgumentException("项目不存在");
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
