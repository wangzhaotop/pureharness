package cn.codez.pureharness.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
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

/**
 * OpenAI 兼容 chat/completions 协议的客户端。整个 SDK 里唯一碰网络的地方。
 * <p>
 * 手写的核心就三步：
 * <ol>
 *   <li>组报文：Message → Map（第一步的 toWire）</li>
 *   <li>发出去：HttpClient POST 一个 JSON 字符串</li>
 *   <li>拆回来：响应 JSON → ChatResponse（第二步的 fromWire）</li>
 * </ol>
 * 官方 SDK 干的就是这三步，外面再包一层 builder 和重试。
 * <p>
 * baseUrl 里通常已经带了版本号：
 * <pre>
 * new OpenAiChatModel("https://api.deepseek.com/v1", key, "deepseek-chat")
 * // 实际请求 https://api.deepseek.com/v1/chat/completions
 * </pre>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-09
 */
public final class OpenAiChatModel implements ChatModel {

    /** baseUrl 之后拼接的端点路径。 */
    public static final String DEFAULT_ENDPOINT = "/chat/completions";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final String endpoint;
    private final Duration timeout;
    private final HttpClient http;

    public OpenAiChatModel(String baseUrl, String apiKey, String model) {
        this(baseUrl, apiKey, model, DEFAULT_ENDPOINT);
    }

    public OpenAiChatModel(String baseUrl, String apiKey, String model, String endpoint) {
        this(baseUrl, apiKey, model, endpoint, Duration.ofSeconds(120));
    }

    public OpenAiChatModel(String baseUrl, String apiKey, String model, String endpoint, Duration timeout) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl 不能为空");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model 不能为空");
        }
        this.baseUrl = baseUrl.strip().replaceAll("/+$", "");   // 去掉结尾斜杠，免得拼出 //
        this.apiKey = apiKey == null ? "" : apiKey.strip();
        this.model = model.strip();
        this.endpoint = normalizeEndpoint(endpoint);
        this.timeout = timeout == null ? Duration.ofSeconds(120) : timeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Override
    public String modelName() {
        return model;
    }

    @Override
    public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages 不能为空");
        }

        // ① 组报文
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        List<Object> wireMessages = new ArrayList<>();
        for (Message message : messages) {
            wireMessages.add(message.toWire());
        }
        body.put("messages", wireMessages);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
        }

        // ② 发出去
        String raw = post(body);

        // ③ 拆回来
        return ChatResponse.fromWire(parse(raw));
    }

    /** 真正发 HTTP 的地方。想加日志、加 trace、加重试，都在这个方法的边界上做。 */
    private String post(Map<String, Object> body) {
        String json;
        try {
            json = MAPPER.writeValueAsString(body);
        } catch (IOException e) {
            throw new IllegalStateException("请求体序列化失败", e);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + endpoint))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        // 免鉴权的本地网关不带头
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }

        HttpResponse<String> response;
        try {
            response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new LlmException(-1, null, "网络错误：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            // 恢复中断标记——吞掉 InterruptedException 是 Java 并发里最常见的 bug 之一
            Thread.currentThread().interrupt();
            throw new LlmException(-1, null, "请求被中断", e);
        }

        if (response.statusCode() / 100 != 2) {
            throw new LlmException(response.statusCode(), response.body());
        }
        return response.body();
    }

    private Map<String, Object> parse(String raw) {
        try {
            return MAPPER.readValue(raw, MAP_TYPE);
        } catch (IOException e) {
            throw new LlmException(-1, raw, "响应不是合法 JSON", e);
        }
    }

    private static String normalizeEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return DEFAULT_ENDPOINT;
        }
        String value = endpoint.strip();
        return value.startsWith("/") ? value : "/" + value;
    }
}
