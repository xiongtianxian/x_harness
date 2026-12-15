package com.xharness.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * GitLab 连通性检测：保存个人 GitLab 账号前，用 token 调 GitLab API 验证是否可用。
 * <p>
 * 调用 GET {base}/api/v4/user：能拿到当前 token 所属用户即视为连通；401/403/超时都会带原因抛出，
 * 由上层阻止保存，避免把无效 token 写进密钥库。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitLabProbeService {

    private final HarnessProperties props;
    private final ObjectMapper mapper = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /**
     * 校验 token 能否连通 GitLab，不通直接抛 BizException。
     * 填了 gitlabUser 时还会比对 token 归属，避免把 A 的 token 配到 B 名下。
     */
    public void verify(String token, String gitlabUser) {
        if (!StringUtils.hasText(token)) {
            throw new BizException("请填写 Access Token");
        }
        String base = baseUrl();
        String url = base + "/api/v4/user";
        HttpResponse<String> resp;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("PRIVATE-TOKEN", token)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (java.net.http.HttpConnectTimeoutException e) {
            throw new BizException("无法连通 GitLab（" + base + "）：连接超时，请检查中心机网络");
        } catch (java.net.UnknownHostException e) {
            throw new BizException("无法连通 GitLab（" + base + "）：地址解析失败");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("GitLab 连通检测被中断，请重试");
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new BizException("无法连通 GitLab（" + base + "）：" + msg.replace(token, "***"));
        }

        int status = resp.statusCode();
        if (status == 401) throw new BizException("GitLab 认证失败（401）：Access Token 无效或已过期");
        if (status == 403) throw new BizException("GitLab 拒绝访问（403）：Token 缺少 read_user 权限");
        if (status != 200) throw new BizException("GitLab 连通检测失败（HTTP " + status + "）：" + base);

        String username = null;
        try {
            JsonNode root = mapper.readTree(resp.body());
            username = root.path("username").asText(null);
        } catch (Exception ignored) {
            // 返回体不是 JSON 时不影响连通结论
        }
        String want = gitlabUser == null ? null : gitlabUser.trim();
        if (StringUtils.hasText(want) && StringUtils.hasText(username) && !want.equalsIgnoreCase(username)) {
            throw new BizException("Token 属于 GitLab 用户 " + username + "，与填写的用户名 " + want + " 不一致");
        }
        log.info("GitLab 连通检测通过：{} @ {}", username, base);
    }

    private String baseUrl() {
        String b = props.getGitlabBaseUrl();
        if (!StringUtils.hasText(b)) b = "http://172.16.10.175";
        b = b.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }
}
