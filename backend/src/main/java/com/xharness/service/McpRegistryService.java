package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import com.xharness.entity.McpServer;
import com.xharness.mapper.McpServerMapper;
import com.xharness.security.AccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** MCP Server 注册表：全局 + 项目级 */
@Service
@RequiredArgsConstructor
public class McpRegistryService {

    private final McpServerMapper mcpServerMapper;
    private final AccessService access;
    private final HarnessProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** 列出可用 MCP：全局的 + 指定项目下的（项目级配置只对能访问该项目的人可见） */
    public List<McpServer> list(Long projectId, Long operatorId) {
        if (projectId != null && !access.canAccess(operatorId, projectId)) {
            throw new BizException(403, "无权查看该项目下的 MCP 配置");
        }
        LambdaQueryWrapper<McpServer> q = new LambdaQueryWrapper<>();
        q.eq(McpServer::getStatus, 1);
        if (projectId == null) {
            q.eq(McpServer::getScope, "GLOBAL");
        } else {
            q.and(w -> w.eq(McpServer::getScope, "GLOBAL")
                    .or(o -> o.eq(McpServer::getScope, "PROJECT").eq(McpServer::getProjectId, projectId)));
        }
        q.orderByDesc(McpServer::getBuiltin).orderByAsc(McpServer::getId);
        return mcpServerMapper.selectList(q);
    }

    public McpServer get(Long id) {
        McpServer s = mcpServerMapper.selectById(id);
        if (s == null) throw new BizException("MCP 不存在");
        return s;
    }

    public void create(McpServer s, Long operatorId) {
        s.setId(null);
        if (!StringUtils.hasText(s.getName())) throw new BizException("MCP 名称不能为空");
        validateType(s);
        if (s.getScope() == null) s.setScope("GLOBAL");
        // 全局 MCP 对所有人生效，只有管理员能新增；项目级由项目权限控制
        if ("GLOBAL".equalsIgnoreCase(s.getScope()) && !access.isAdmin(operatorId)) {
            throw new BizException(403, "全局 MCP 仅管理员可新增，如需隔离请选择项目级作用域");
        }
        validateScope(s, operatorId);
        if (s.getBuiltin() == null) s.setBuiltin(0);
        if (s.getStatus() == null) s.setStatus(1);
        mcpServerMapper.insert(s);
    }

    public void update(McpServer s, Long operatorId) {
        McpServer old = get(s.getId());
        if (old.getBuiltin() != null && old.getBuiltin() == 1) {
            throw new BizException("内置 MCP 不可修改");
        }
        // 只能改自己能访问的项目级配置；全局配置仅管理员可改
        if ("PROJECT".equals(old.getScope()) && !access.canAccess(operatorId, old.getProjectId())) {
            throw new BizException(403, "无权修改该项目下的 MCP");
        }
        if (!"PROJECT".equals(old.getScope()) && !access.isAdmin(operatorId)) {
            throw new BizException(403, "全局 MCP 仅管理员可修改");
        }
        validateType(s);
        if (s.getScope() != null && !"PROJECT".equalsIgnoreCase(s.getScope()) && !access.isAdmin(operatorId)) {
            throw new BizException(403, "全局 MCP 仅管理员可维护");
        }
        validateScope(s, operatorId);
        mcpServerMapper.updateById(s);
    }

    public void delete(Long id, Long operatorId) {
        McpServer old = get(id);
        if (old.getBuiltin() != null && old.getBuiltin() == 1) {
            throw new BizException("内置 MCP 不可删除");
        }
        if ("PROJECT".equals(old.getScope())) {
            if (!access.canAccess(operatorId, old.getProjectId())) {
                throw new BizException(403, "无权删除该项目下的 MCP");
            }
        } else if (!access.isAdmin(operatorId)) {
            throw new BizException(403, "全局 MCP 仅管理员可删除");
        }
        mcpServerMapper.deleteById(id);
    }

    /** 项目级 MCP 必须指定项目，且操作人要有该项目权限；全局 MCP 清空项目字段 */
    private void validateScope(McpServer s, Long operatorId) {
        String scope = s.getScope() == null ? "GLOBAL" : s.getScope().toUpperCase();
        if ("PROJECT".equals(scope)) {
            if (s.getProjectId() == null) throw new BizException("项目级 MCP 必须选择所属项目");
            if (!access.canAccess(operatorId, s.getProjectId())) {
                throw new BizException(403, "无权在该项目下配置 MCP");
            }
        } else {
            s.setProjectId(null);
        }
    }

    private void validateType(McpServer s) {
        String type = s.getType() == null ? "STDIO" : s.getType().toUpperCase();
        s.setType(type);
        if ("STDIO".equals(type) && !StringUtils.hasText(s.getCommand())) {
            throw new BizException("STDIO 类型必须填写启动命令");
        }
        if (!"STDIO".equals(type) && !StringUtils.hasText(s.getUrl())) {
            throw new BizException("SSE/HTTP 类型必须填写地址");
        }
    }

    /**
     * 连通性测试（不落库）：STDIO 尝试启动进程并观察是否立即退出；SSE/HTTP 发一次 GET 看是否返回 2xx。
     */
    public Map<String, Object> test(McpServer s) {
        Map<String, Object> r = new LinkedHashMap<>();
        long begin = System.currentTimeMillis();
        try {
            String type = s.getType() == null ? "STDIO" : s.getType().toUpperCase();
            if ("STDIO".equals(type)) {
                testStdio(s, r);
            } else {
                testHttp(s, r);
            }
        } catch (Exception e) {
            r.put("ok", false);
            r.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        r.putIfAbsent("ok", false);
        r.put("latencyMs", System.currentTimeMillis() - begin);
        return r;
    }

    private void testStdio(McpServer s, Map<String, Object> r) throws Exception {
        if (!StringUtils.hasText(s.getCommand())) throw new BizException("请填写启动命令");
        List<String> cmd = new ArrayList<>();
        cmd.add(s.getCommand().trim());
        cmd.addAll(parseArgs(s.getArgsJson()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        boolean exited = p.waitFor(2, TimeUnit.SECONDS);
        if (exited) {
            String out;
            try (InputStream is = p.getInputStream()) {
                out = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            r.put("ok", false);
            r.put("message", "进程启动后立即退出(code=" + p.exitValue() + "): " + tail(out));
        } else {
            p.destroyForcibly();
            r.put("ok", true);
            r.put("message", "命令可正常启动（测试进程已自动结束）");
        }
    }

    private void testHttp(McpServer s, Map<String, Object> r) throws Exception {
        if (!StringUtils.hasText(s.getUrl())) throw new BizException("请填写地址");
        String url = s.getUrl().trim();
        // 内置 MCP 存的是相对路径，测试时按平台对外地址补全
        if (url.startsWith("/") && StringUtils.hasText(props.getPublicBaseUrl())) {
            url = props.getPublicBaseUrl().replaceAll("/+$", "") + url;
        }
        if (url.contains("{projectId}")) {
            if (s.getProjectId() == null) throw new BizException("地址包含 {projectId} 占位，请选择所属项目后再测试");
            url = url.replace("{projectId}", String.valueOf(s.getProjectId()));
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8))
                .header("Accept", "text/event-stream, application/json")
                .GET()
                .build();
        HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        int code = resp.statusCode();
        // SSE 是长连接：拿到响应头即可判定连通，立即关闭流
        try (InputStream body = resp.body()) {
            // no-op
        }
        boolean builtinEndpoint = url.contains("/api/mcp/");
        if (code >= 200 && code < 300) {
            r.put("ok", true);
            r.put("message", "端点可访问（HTTP " + code + "）");
        } else if (builtinEndpoint && (code == 401 || code == 403)) {
            // 平台内置 MCP 现在要求鉴权，匿名探测被拒绝恰恰说明端点在线且受保护
            r.put("ok", true);
            r.put("message", "端点在线（内置 MCP 需鉴权，执行任务时会自动携带令牌）");
        } else if (code == 401 || code == 403) {
            r.put("ok", false);
            r.put("message", "端点拒绝访问（HTTP " + code + "），请检查鉴权配置");
        } else if (code == 404) {
            r.put("ok", false);
            r.put("message", "端点不存在（HTTP 404），请检查地址是否正确");
        } else {
            r.put("ok", false);
            r.put("message", "端点响应异常（HTTP " + code + "）");
        }
    }

    private List<String> parseArgs(String json) {
        if (!StringUtils.hasText(json)) return List.of();
        try {
            JsonNode root = objectMapper.readTree(json);
            List<String> out = new ArrayList<>();
            if (root.isArray()) root.forEach(n -> out.add(n.asText()));
            return out;
        } catch (Exception e) {
            throw new BizException("参数不是合法的 JSON 数组: " + e.getMessage());
        }
    }

    private String tail(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= 300 ? t : t.substring(t.length() - 300);
    }
}
