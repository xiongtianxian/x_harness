package com.xharness.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.dto.ModelBalance;
import com.xharness.entity.Model;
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
import java.util.Locale;

/**
 * 模型账户余额查询。
 * <p>
 * 用用户自己为该模型配置的 Key 调服务商余额接口，只读、不消耗额度。
 * 目前支持公开余额接口的服务商：
 * <ul>
 *   <li>DeepSeek：GET {base}/user/balance</li>
 *   <li>Moonshot：GET {base}/users/me/balance</li>
 * </ul>
 * 其余服务商（智谱、DashScope、OpenAI、Anthropic 等）没有公开余额接口，直接返回「不支持」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelBalanceService {

    private final ModelService modelService;
    private final ObjectMapper mapper = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public ModelBalance query(Long modelId, Long personId) {
        Model m = modelService.getVisible(modelId, personId);
        ModelBalance r = new ModelBalance();
        r.setModelId(m.getId());
        r.setSupported(false);

        String key = modelService.getPersonKey(personId, modelId);
        if (!StringUtils.hasText(key)) {
            r.setMessage("尚未配置 Key");
            return r;
        }

        String p = ((m.getProvider() == null ? "" : m.getProvider()) + " "
                + (m.getApiBase() == null ? "" : m.getApiBase())).toLowerCase(Locale.ROOT);
        if (p.contains("deepseek")) return deepseek(m, key, r);
        if (p.contains("moonshot") || p.contains("kimi")) return moonshot(m, key, r);

        r.setMessage("该服务商未提供余额查询接口，请到服务商控制台查看");
        return r;
    }

    private ModelBalance deepseek(Model m, String key, ModelBalance r) {
        String base = baseOf(m, "https://api.deepseek.com");
        if (base.endsWith("/v1")) base = base.substring(0, base.length() - 3);
        Resp resp = send(base + "/user/balance", key);
        if (resp.error != null) return fail(r, resp.error);
        if (!resp.ok()) return fail(r, httpError(resp));

        try {
            JsonNode root = mapper.readTree(resp.body);
            JsonNode infos = root.path("balance_infos");
            r.setSupported(true);
            if (infos.isArray() && !infos.isEmpty()) {
                JsonNode info = infos.get(0);
                r.setCurrency(text(info, "currency", "CNY"));
                r.setAmount(text(info, "total_balance", null));
                r.setMessage(root.path("is_available").asBoolean(true)
                        ? "可用余额 " + nvl(r.getAmount()) + " " + nvl(r.getCurrency())
                        : "余额不足，账户不可用");
            } else {
                r.setMessage("服务商未返回余额信息");
            }
            return r;
        } catch (Exception e) {
            return fail(r, "余额响应解析失败：" + e.getMessage());
        }
    }

    private ModelBalance moonshot(Model m, String key, ModelBalance r) {
        String base = baseOf(m, "https://api.moonshot.cn/v1");
        if (!base.endsWith("/v1")) base = base + "/v1";
        Resp resp = send(base + "/users/me/balance", key);
        if (resp.error != null) return fail(r, resp.error);
        if (!resp.ok()) return fail(r, httpError(resp));

        try {
            JsonNode root = mapper.readTree(resp.body);
            JsonNode data = root.path("data");
            r.setSupported(true);
            String amount = text(data, "available_balance", null);
            if (amount == null) {
                r.setMessage("服务商未返回余额信息");
                return r;
            }
            r.setAmount(amount);
            r.setCurrency("CNY");
            r.setMessage("可用余额 " + amount + " CNY");
            return r;
        } catch (Exception e) {
            return fail(r, "余额响应解析失败：" + e.getMessage());
        }
    }

    // ---------------- 工具方法 ----------------

    private String baseOf(Model m, String defaultBase) {
        String b = StringUtils.hasText(m.getApiBase()) ? m.getApiBase().trim() : defaultBase;
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    private String text(JsonNode node, String field, String def) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) return def;
        String s = v.asText();
        return StringUtils.hasText(s) ? s : def;
    }

    private String nvl(String s) {
        return s == null ? "-" : s;
    }

    private Resp send(String url, String key) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + key)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Resp r = new Resp();
            r.status = resp.statusCode();
            r.body = resp.body();
            return r;
        } catch (java.net.http.HttpConnectTimeoutException e) {
            return Resp.error("连接超时：无法访问该服务商余额接口");
        } catch (java.net.http.HttpTimeoutException e) {
            return Resp.error("响应超时，服务商余额接口较慢或网络受限");
        } catch (java.net.UnknownHostException e) {
            return Resp.error("域名解析失败，请检查 API Base 配置");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resp.error("查询被中断");
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return Resp.error("请求失败：" + msg.replace(key, "***"));
        }
    }

    private String httpError(Resp resp) {
        String detail = "";
        if (StringUtils.hasText(resp.body)) {
            try {
                JsonNode root = mapper.readTree(resp.body);
                String msg = root.path("error").path("message").asText(
                        root.path("message").asText(""));
                if (StringUtils.hasText(msg)) detail = "：" + msg;
            } catch (Exception ignored) {
            }
        }
        return switch (resp.status) {
            case 401 -> "Key 无效或已失效（401）" + detail;
            case 403 -> "无权限查询余额（403）" + detail;
            case 404 -> "余额接口不存在（404），请检查 API Base" + detail;
            default -> "查询失败（HTTP " + resp.status + "）" + detail;
        };
    }

    private ModelBalance fail(ModelBalance r, String message) {
        r.setMessage(message);
        return r;
    }

    /** 一次 HTTP 尝试的原始结果 */
    private static class Resp {
        int status;
        String body;
        String error;

        boolean ok() {
            return status >= 200 && status < 300;
        }

        static Resp error(String error) {
            Resp r = new Resp();
            r.error = error;
            return r;
        }
    }
}
