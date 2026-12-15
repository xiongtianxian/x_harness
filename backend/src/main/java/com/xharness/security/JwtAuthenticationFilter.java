package com.xharness.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.xharness.entity.Person;
import com.xharness.mapper.PersonMapper;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /** 注入给智能体进程的受限令牌（scope=agent）只允许调用这些接口，避免越权代表用户操作 */
    private static final Set<String> AGENT_ALLOWED_PATHS = Set.of(
            "/memory/proposal", "/memory/task", "/memory/retrieve");

    private final JwtUtil jwtUtil;
    private final PersonMapper personMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = null;
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            token = header.substring(7);
        } else {
            // EventSource / mcp-remote 无法设置请求头，SSE 与 MCP 端点通过 query 参数传递 token
            String queryToken = request.getParameter("token");
            if (queryToken != null && !queryToken.isBlank()) {
                token = queryToken;
            }
        }
        if (token != null) {
            try {
                Claims claims = jwtUtil.parse(token);
                Long personId = Long.valueOf(claims.getSubject());
                String scope = claims.get("scope", String.class);
                if ("agent".equals(scope) && !agentAllowed(request)) {
                    // 受限令牌越界：直接按未认证处理
                    SecurityContextHolder.clearContext();
                    chain.doFilter(request, response);
                    return;
                }
                // 被停用/删除的人员，旧 token 立即失效
                Person p = personMapper.selectById(personId);
                if (p != null && p.getStatus() != null && p.getStatus() == 1) {
                    UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                            personId, null, List.of());
                    SecurityContextHolder.getContext().setAuthentication(auth);
                } else {
                    SecurityContextHolder.clearContext();
                }
            } catch (Exception ignored) {
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }

    /** scope=agent 的令牌只放行记忆提案与 MCP 调用（MCP 端点自身再校验项目权限与 taskId） */
    private boolean agentAllowed(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String ctx = request.getContextPath();
        String path = ctx != null && !ctx.isEmpty() && uri.startsWith(ctx) ? uri.substring(ctx.length()) : uri;
        // MCP：GET 用于 SSE 建连，POST 用于 JSON-RPC
        if (path.startsWith("/mcp/")) return true;
        if (!"POST".equalsIgnoreCase(request.getMethod())) return false;
        if (AGENT_ALLOWED_PATHS.contains(path)) return true;
        // /memory/task 支持带具体任务 id 的子路径
        return path.startsWith("/memory/task");
    }
}
