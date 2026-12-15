package com.xharness.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xharness.dto.KeyTestResult;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 模型 API Key 连通性探测。
 * <p>
 * 只做「能不能通、通多久」，不发真实业务请求、不消耗可见额度：
 * 1) 先打 GET {base}/models —— 零 token，能顺带确认模型标识是否存在；
 * 2) 不支持该接口的服务商，退化为一条 max_tokens=1 的最小对话请求；
 * 3) Anthropic 走它自己的 /messages 协议头（x-api-key + anthropic-version）。
 * 结论统一成 {@link KeyTestResult}，前端在模型列表里直接显示灯与延迟。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelProbeService {

    private final ModelService modelService;
    private final ObjectMapper mapper = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public KeyTestResult test(Long modelId, Long personId) {
        Model m = modelService.getVisible(modelId, personId);
        KeyTestResult r = new KeyTestResult();
        r.setModelId(m.getId());
        r.setModelName(m.getName());

        String key = modelService.getPersonKey(personId, modelId);
        if (!StringUtils.hasText(key)) {
            r.setOk(false);
            r.setMessage("你还没有为 " + m.getName() + " 配置 API Key，请到「个人中心」配置后再测试");
            return r;
        }

        String base = baseUrl(m);
        String apiModel = apiModelName(m);
        boolean anthropic = isAnthropic(m);
        long begin = System.currentTimeMillis();

        // 1) 零成本的模型列表探测
        Attempt listTry = null;
        if (!anthropic) {
            listTry = get(base + "/models", key);
            if (listTry.ok) {
                r.setOk(true);
                r.setEndpoint(base + "/models");
                r.setLatencyMs(System.currentTimeMillis() - begin);
                Boolean found = containsModel(listTry.body, apiModel);
                r.setTargetFound(found);
                r.setMessage(Boolean.TRUE.equals(found)
                        ? "Key 有效，模型列表包含 " + apiModel
                        : "Key 有效，但模型列表里没有 " + apiModel + "，请核对模型标识");
                return r;
            }
            // 401/403 说明 Key 本身有问题，不必再试对话接口
            if (listTry.status == 401 || listTry.status == 403) {
                return fail(r, begin, listTry);
            }
        }

        // 2) 最小对话请求
        Attempt chat = anthropic ? anthropicPing(base, key, apiModel) : chatPing(base, key, apiModel);
        if (chat.ok) {
            r.setOk(true);
            r.setEndpoint(chat.url);
            r.setLatencyMs(System.currentTimeMillis() - begin);
            r.setMessage(anthropic ? "Key 有效，Anthropic 接口可用" : "Key 有效，模型可正常对话");
            return r;
        }

        // 两条都失败时，报更有信息量的那个
        Attempt worse = (listTry != null && listTry.status != 404 && listTry.status != 405) ? listTry : chat;
        return fail(r, begin, worse);
    }

    // ---------------- 探测实现 ----------------

    private Attempt get(String url, String key) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + key)
                .header("Accept", "application/json")
                .GET()
                .build();
        return send(req, url, key);
    }

    private Attempt chatPing(String base, String key, String apiModel) {
        String url = base + "/chat/completions";
        String body;
        try {
            body = mapper.writeValueAsString(Map.of(
                    "model", apiModel,
                    "messages", List.of(Map.of("role", "user", "content", "ping")),
                    "max_tokens", 1,
                    "stream", false));
        } catch (Exception e) {
            return Attempt.ofError(url, "请求体构造失败：" + e.getMessage());
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return send(req, url, key);
    }

    private Attempt anthropicPing(String base, String key, String apiModel) {
        String url = base + "/messages";
        String body;
        try {
            body = mapper.writeValueAsString(Map.of(
                    "model", apiModel,
                    "max_tokens", 1,
                    "messages", List.of(Map.of("role", "user", "content", "ping"))));
        } catch (Exception e) {
            return Attempt.ofError(url, "请求体构造失败：" + e.getMessage());
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("x-api-key", key)
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return send(req, url, key);
    }

    private Attempt send(HttpRequest req, String url, String key) {
        try {
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Attempt a = new Attempt();
            a.url = url;
            a.status = resp.statusCode();
            a.body = resp.body();
            a.ok = resp.statusCode() >= 200 && resp.statusCode() < 300;
            return a;
        } catch (java.net.http.HttpConnectTimeoutException e) {
            return Attempt.ofError(url, "连接超时：无法访问 " + hostOf(url));
        } catch (java.net.http.HttpTimeoutException e) {
            return Attempt.ofError(url, "响应超时（20s），服务商可能较慢或网络受限");
        } catch (java.net.UnknownHostException e) {
            return Attempt.ofError(url, "域名解析失败：" + hostOf(url));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Attempt.ofError(url, "探测被中断");
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            // 避免把 Key 回显进日志/响应
            msg = msg.replace(key, "***");
            return Attempt.ofError(url, "请求失败：" + msg);
        }
    }

    private KeyTestResult fail(KeyTestResult r, long begin, Attempt a) {
        r.setOk(false);
        r.setEndpoint(a.url);
        r.setLatencyMs(System.currentTimeMillis() - begin);
        r.setMessage(describe(a));
        return r;
    }

    /** 把 HTTP 状态与响应体翻译成一句人话 */
    private String describe(Attempt a) {
        if (a.error != null) return a.error;
        String detail = errorMessage(a.body);
        String suffix = StringUtils.hasText(detail) ? "：" + detail : "";
        return switch (a.status) {
            case 401 -> "认证失败（401），Key 无效或已失效" + suffix;
            case 403 -> "无权限（403），Key 可能没有该模型的使用权限" + suffix;
            case 404 -> "接口不存在（404），请检查 API Base 是否填对" + suffix;
            case 429 -> "触发限流或额度不足（429）" + suffix;
            default -> {
                if (a.status >= 500) yield "服务商异常（" + a.status + "）" + suffix;
                yield "失败（HTTP " + a.status + "）" + suffix;
            }
        };
    }

    /** 从各家错误响应里挖出 message：OpenAI 兼容 / Anthropic / 纯文本兜底 */
    private String errorMessage(String body) {
        if (!StringUtils.hasText(body)) return null;
        try {
            JsonNode root = mapper.readTree(body);
            String msg = root.path("error").path("message").asText(null);
            if (!StringUtils.hasText(msg)) msg = root.path("error").path("msg").asText(null);
            if (!StringUtils.hasText(msg)) msg = root.path("message").asText(null);
            if (!StringUtils.hasText(msg)) msg = root.path("msg").asText(null);
            if (StringUtils.hasText(msg)) return truncate(msg);
        } catch (Exception ignored) {
            // 非 JSON，走下面的纯文本截断
        }
        return truncate(body.replaceAll("\\s+", " ").trim());
    }

    private String truncate(String s) {
        if (s == null) return null;
        return s.length() <= 180 ? s : s.substring(0, 180) + "…";
    }

    /** 判断 /models 返回里是否含目标模型（各家字段不统一，做宽松匹配） */
    private Boolean containsModel(String body, String apiModel) {
        if (!StringUtils.hasText(body) || !StringUtils.hasText(apiModel)) return null;
        try {
            JsonNode root = mapper.readTree(body);
            List<JsonNode> items = new ArrayList<>();
            JsonNode data = root.path("data");
            if (data.isArray()) data.forEach(items::add);
            JsonNode models = root.path("models");
            if (models.isArray()) models.forEach(items::add);
            if (items.isEmpty()) return null;
            String want = apiModel.toLowerCase(Locale.ROOT);
            for (JsonNode it : items) {
                String id = it.isTextual() ? it.asText() : it.path("id").asText(it.path("name").asText(""));
                if (id == null) continue;
                String got = id.toLowerCase(Locale.ROOT);
                if (got.equals(want) || got.endsWith("/" + want)) return true;
            }
            return false;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- 地址与模型名归一化 ----------------

    private String baseUrl(Model m) {
        String b = m.getApiBase();
        if (!StringUtils.hasText(b)) b = defaultBase(m.getProvider());
        b = b.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        // 已经带版本段（/v1、/v4、/api/paas/v4 之类）就不再追加
        if (b.matches(".*/v\\d+$")) return b;
        return b + "/v1";
    }

    private String defaultBase(String provider) {
        String p = provider == null ? "" : provider.toLowerCase(Locale.ROOT);
        if (p.contains("deepseek")) return "https://api.deepseek.com";
        if (p.contains("zhipu") || p.contains("glm") || p.contains("智谱") || p.contains("bigmodel"))
            return "https://open.bigmodel.cn/api/paas/v4";
        if (p.contains("moonshot") || p.contains("kimi")) return "https://api.moonshot.cn/v1";
        if (p.contains("dashscope") || p.contains("qwen") || p.contains("阿里") || p.contains("百炼"))
            return "https://dashscope.aliyuncs.com/compatible-mode/v1";
        if (p.contains("anthropic") || p.contains("claude")) return "https://api.anthropic.com/v1";
        return "https://api.openai.com/v1";
    }

    private boolean isAnthropic(Model m) {
        String p = (m.getProvider() == null ? "" : m.getProvider()).toLowerCase(Locale.ROOT);
        return p.contains("anthropic") || p.contains("claude");
    }

    /** deepseek/deepseek-v4-pro → deepseek-v4-pro；没有斜杠时用模型标识本身 */
    private String apiModelName(Model m) {
        String k = m.getModelKey();
        if (!StringUtils.hasText(k)) return m.getName();
        int i = k.indexOf('/');
        return i >= 0 && i < k.length() - 1 ? k.substring(i + 1) : k;
    }

    private String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    /** 一次 HTTP 尝试的原始结果 */
    private static class Attempt {
        String url;
        int status;
        String body;
        String error;
        boolean ok;

        static Attempt ofError(String url, String error) {
            Attempt a = new Attempt();
            a.url = url;
            a.error = error;
            return a;
        }
    }
}
