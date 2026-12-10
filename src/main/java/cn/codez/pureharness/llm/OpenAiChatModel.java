package cn.codez.pureharness.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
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
import java.util.TreeMap;
import java.util.function.Consumer;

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

    // ============================================================
    // 非流式
    // ============================================================

    @Override
    public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
        Map<String, Object> body = buildBody(messages, tools);
        String raw = postJson(body);
        return ChatResponse.fromWire(parse(raw));
    }

    // ============================================================
    // 流式
    // ============================================================

    @Override
    public ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                   Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
        Map<String, Object> body = buildBody(messages, tools);
        body.put("stream", true);
        // 让服务端在最后补一个只带 usage 的块。不加的话流式拿不到 token 数。
        body.put("stream_options", Map.of("include_usage", true));

        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        // 按 index 聚合 tool_calls 的分片桶。TreeMap 保证顺序跟 index 一致。
        Map<Integer, ToolCallAccumulator> calls = new TreeMap<>();
        String finishReason = null;
        Usage usage = Usage.ZERO;

        try (SseStream sse = postSse(body)) {
            for (String payload : sse) {
                Trace.chunk(payload);
                // [DONE] 不是 JSON，别丢给解析器
                if (payload.isEmpty() || "[DONE]".equals(payload)) {
                    continue;
                }

                Map<String, Object> chunk;
                try {
                    chunk = MAPPER.readValue(payload, MAP_TYPE);
                } catch (IOException ignored) {
                    continue;   // 偶发的非 JSON 行（心跳等），跳过就好，别让整个流崩掉
                }

                // 收尾块：choices 为空，只有 usage
                Map<String, Object> chunkUsage = Wire.asObj(chunk.get("usage"));
                if (chunkUsage != null) {
                    usage = Usage.fromWire(chunkUsage);
                }

                List<Object> choices = Wire.asList(chunk.get("choices"));
                if (choices == null || choices.isEmpty()) {
                    continue;
                }
                Map<String, Object> choice = Wire.asObj(choices.get(0));

                String fr = Wire.str(choice, "finish_reason");
                if (fr != null) {
                    finishReason = fr;   // 只有最后一个有效块才带，中途都是 null
                }

                Map<String, Object> delta = Wire.asObj(choice.get("delta"));
                if (delta == null) {
                    continue;
                }

                // 推理通道：独立回调，不能跟正文混流
                String reasoningDelta = Wire.str(delta, "reasoning_content");
                if (reasoningDelta != null && !reasoningDelta.isEmpty()) {
                    reasoning.append(reasoningDelta);
                    onReasoningDelta.accept(reasoningDelta);
                }

                // 正文通道
                String text = Wire.str(delta, "content");
                if (text != null && !text.isEmpty()) {
                    content.append(text);
                    onDelta.accept(text);
                }

                // 工具调用：碎片化，按 index 拼
                List<Object> toolCallDeltas = Wire.asList(delta.get("tool_calls"));
                if (toolCallDeltas != null) {
                    for (Object rawDelta : toolCallDeltas) {
                        accumulateToolCall(Wire.asObj(rawDelta), calls);
                    }
                }
            }
        }

        List<ToolCall> toolCalls = new ArrayList<>();
        for (ToolCallAccumulator accumulator : calls.values()) {
            toolCalls.add(accumulator.toToolCall());
        }
        Message message = new Message(Message.ASSISTANT, content.toString(), toolCalls, null);
        return new ChatResponse(message, usage, finishReason);
    }

    /**
     * 把一个 tool_calls 增量片并进桶里。
     * <p>
     * 协议规定：{@code id} 和 {@code name} 只在**第一片**出现，后续片只带
     * {@code arguments} 的一段字符串。所以三者都得按"有值才覆盖/追加"处理。
     */
    private static void accumulateToolCall(Map<String, Object> delta,
                                           Map<Integer, ToolCallAccumulator> calls) {
        if (delta == null) {
            return;
        }
        int index = (int) Wire.num(delta, "index", calls.size());
        ToolCallAccumulator accumulator = calls.computeIfAbsent(index, key -> new ToolCallAccumulator());

        String id = Wire.str(delta, "id");
        if (id != null && !id.isEmpty()) {
            accumulator.id = id;
        }

        Map<String, Object> function = Wire.asObj(delta.get("function"));
        if (function != null) {
            String name = Wire.str(function, "name");
            if (name != null && !name.isEmpty()) {
                accumulator.name = name;
            }
            String arguments = Wire.str(function, "arguments");
            if (arguments != null) {
                accumulator.arguments.append(arguments);
            }
        }
    }

    /** 一条 tool_call 的分片累积器。 */
    private static final class ToolCallAccumulator {
        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();

        ToolCall toToolCall() {
            return new ToolCall(id, name, arguments.toString());
        }
    }

    // ============================================================
    // 报文 + 传输
    // ============================================================

    private Map<String, Object> buildBody(List<Message> messages, List<Map<String, Object>> tools) {
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages 不能为空");
        }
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
        return body;
    }

    /** 一问一答。 */
    private String postJson(Map<String, Object> body) {
        String json = toJson(body);
        Trace.request(baseUrl + endpoint, json);
        HttpRequest request = requestBuilder("application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new LlmException(-1, null, "网络错误：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(-1, null, "请求被中断", e);
        }

        if (response.statusCode() / 100 != 2) {
            Trace.response(response.body());   // 出错时更要看原文
            throw new LlmException(response.statusCode(), response.body());
        }
        Trace.response(response.body());
        return response.body();
    }

    /** 一问多答。返回惰性流，必须 try-with-resources 关闭。 */
    private SseStream postSse(Map<String, Object> body) {
        String json = toJson(body);
        Trace.request(baseUrl + endpoint, json);
        HttpRequest request = requestBuilder("text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();

        HttpResponse<InputStream> response;
        try {
            // ofInputStream：拿到的是还没结束的字节流，所以能边收边处理
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new LlmException(-1, null, "网络错误：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(-1, null, "请求被中断", e);
        }

        if (response.statusCode() / 100 != 2) {
            String errorBody;
            try (InputStream in = response.body()) {
                errorBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                errorBody = null;
            }
            throw new LlmException(response.statusCode(), errorBody);
        }
        return new SseStream(response.body());
    }

    private HttpRequest.Builder requestBuilder(String accept) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + endpoint))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", accept);
        // 免鉴权的本地网关不带头
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        return builder;
    }

    private String toJson(Map<String, Object> body) {
        try {
            return MAPPER.writeValueAsString(body);
        } catch (IOException e) {
            throw new IllegalStateException("请求体序列化失败", e);
        }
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
