package cn.codez.pureharness.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * 模型目录：从 OpenAI 兼容网关的 {@code /v1/models} 读取模型能力。
 * <p>
 * <b>为什么需要它</b>：上下文窗口是模型能力，不是应用配置。手写一个 128K 默认值，
 * 用 1M 窗口的模型时界面会一直显示 128K，压缩也会过早触发。网关的 {@code /models}
 * 通常带 {@code context_length} / {@code context_window} / {@code max_input_tokens}，
 * 直接读它比让用户手工填更准。
 * <p>
 * 失败策略：网关没起、超时、返回格式不对，都静默返回 0，由调用方回退默认值。
 * 成功结果永久缓存；失败结果只缓存 30 秒，避免网关还没起来时每次请求都等超时。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class ModelCatalog {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    /** 失败结果的重试间隔。 */
    private static final long FAILURE_RETRY_MILLIS = 30_000;

    private static final Map<String, CacheEntry> CACHE = new HashMap<>();

    private ModelCatalog() {
    }

    /**
     * 查询模型的上下文窗口大小。
     *
     * @return 正数表示查到了；0 表示查不到（调用方回退默认值）
     */
    public static int contextLength(String baseUrl, String apiKey, String model) {
        if (isBlank(baseUrl) || isBlank(model)) {
            return 0;
        }
        String key = baseUrl.strip() + "|" + model.strip();
        synchronized (CACHE) {
            CacheEntry entry = CACHE.get(key);
            if (entry != null && (entry.value > 0
                    || System.currentTimeMillis() - entry.at < FAILURE_RETRY_MILLIS)) {
                return entry.value;
            }
        }

        int value = fetch(baseUrl.strip(), apiKey == null ? "" : apiKey.strip(), model.strip());
        synchronized (CACHE) {
            CACHE.put(key, new CacheEntry(value, System.currentTimeMillis()));
        }
        return value;
    }

    private static int fetch(String baseUrl, String apiKey, String model) {
        String url = baseUrl.endsWith("/") ? baseUrl + "models" : baseUrl + "/models";
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .GET();
            if (!apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> response = CLIENT.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                return 0;
            }

            JsonNode root = MAPPER.readTree(response.body());
            JsonNode data = root.path("data");
            if (!data.isArray()) {
                return 0;
            }
            for (JsonNode item : data) {
                if (!model.equals(item.path("id").asText(""))) {
                    continue;
                }
                // 不同网关字段名不一样，按优先级取第一个有效值
                for (String field : new String[]{"context_length", "context_window", "max_input_tokens"}) {
                    JsonNode node = item.path(field);
                    if (node.isNumber() && node.asInt() > 0) {
                        return node.asInt();
                    }
                }
            }
        } catch (Exception ignored) {
            // 网关不可用 / 超时 / JSON 异常：静默回退
        }
        return 0;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record CacheEntry(int value, long at) {
    }
}
