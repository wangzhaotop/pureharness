package cn.codez.pureharness.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Streamable HTTP 传输。
 * <p>
 * MCP 的 HTTP 传输不是“一个请求一个响应”那么简单：
 * <ul>
 *   <li>POST 一个 JSON-RPC 请求，响应可能是普通 {@code application/json}，
 *       也可能是一条 {@code text/event-stream}（SSE）流</li>
 *   <li>初始化响应可能带 {@code Mcp-Session-Id}，之后每个请求都要带上</li>
 *   <li>服务器可以开一条 GET SSE 流主动推通知（比如 tools/list_changed）</li>
 *   <li>关闭时发 DELETE 终止会话</li>
 * </ul>
 * 这一版实现了 POST + SSE 响应 + 后台 GET 事件流 + DELETE，覆盖主流 server。
 * OAuth 等鉴权没做——需要鉴权的 server 先在配置里直接给好 Authorization 头。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class HttpTransport implements McpTransport {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final McpServerConfig config;
    private final OAuthTokenProvider oauth;
    private final HttpClient http;
    private final URI endpoint;
    private MessageSink sink;
    private String sessionId;
    private String protocolVersion;
    private volatile boolean closed;
    private volatile InputStream eventStream;

    public HttpTransport(McpServerConfig config) {
        this(config, null);
    }

    public HttpTransport(McpServerConfig config, OAuthTokenProvider oauth) {
        this.config = config;
        this.oauth = oauth;
        this.endpoint = URI.create(config.url());
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public void connect(MessageSink sink) {
        this.sink = sink;
        // HTTP 是惰性连接：第一次请求（initialize）才真正发出去
    }

    @Override
    public void setProtocolVersion(String version) {
        this.protocolVersion = version;
    }

    @Override
    // 不加 synchronized：sampling 可能在 POST 的 SSE 流还没读完时就要发回包，
    // 拿同一把锁会自锁。HttpClient 本身线程安全，sessionId 只写一次。
    public void send(Map<String, Object> message) throws Exception {
        if (closed) {
            throw new IOException("MCP HTTP 连接已关闭");
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(MAPPER.writeValueAsBytes(message)));
            applyHeaders(builder);
            if (sessionId != null) {
                builder.header("Mcp-Session-Id", sessionId);
            }
            if (protocolVersion != null) {
                builder.header("MCP-Protocol-Version", protocolVersion);
            }
            applyOAuth(builder);

            HttpResponse<InputStream> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();

            // 401：丢掉旧 token，刷新/重新授权后再试一次
            if (status == 401 && oauth != null && attempt == 0) {
                closeQuietly(response.body());
                oauth.invalidate();
                continue;
            }

            captureSession(response);
            try (InputStream body = response.body()) {
                if (status >= 400) {
                    throw new IOException("MCP HTTP " + status + "：" + readSnippet(body));
                }
                if (status == 202 || status == 204) {
                    return;   // 通知被接收，没有响应体
                }
                String contentType = response.headers().firstValue("content-type").orElse("");
                if (contentType.toLowerCase().contains("text/event-stream")) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(body, StandardCharsets.UTF_8));
                    readSse(reader);
                } else {
                    byte[] bytes = readAll(body);
                    if (bytes.length > 0) {
                        dispatchJson(new String(bytes, StandardCharsets.UTF_8));
                    }
                }
            }
            return;
        }
        throw new IOException("MCP HTTP 401：OAuth 重新授权后仍未通过");
    }

    private void applyOAuth(HttpRequest.Builder builder) throws Exception {
        if (oauth == null) {
            return;
        }
        String token = oauth.accessToken();
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
    }

    /**
     * 开一条后台 GET SSE 流。服务器不支持（404/405）就静默放弃——
     * 协议允许客户端不接收服务器主动通知。
     */
    @Override
    public void openEventStream() {
        Thread thread = new Thread(() -> {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofHours(2))
                        .header("Accept", "text/event-stream")
                        .GET();
                applyHeaders(builder);
                if (sessionId != null) {
                    builder.header("Mcp-Session-Id", sessionId);
                }
                if (protocolVersion != null) {
                    builder.header("MCP-Protocol-Version", protocolVersion);
                }
                applyOAuth(builder);
                HttpResponse<InputStream> response = http.send(builder.build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() != 200) {
                    closeQuietly(response.body());
                    return;
                }
                eventStream = response.body();
                try (InputStream body = eventStream) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(body, StandardCharsets.UTF_8));
                    readSse(reader);
                }
            } catch (Exception e) {
                if (!closed) {
                    System.err.println("[mcp:" + config.name() + "] 事件流结束：" + e.getMessage());
                }
            }
        }, "mcp-" + config.name() + "-events");
        thread.setDaemon(true);
        thread.start();
    }

    private void readSse(BufferedReader reader) throws IOException {
        String event = null;
        StringBuilder data = new StringBuilder();
        String line;
        while (!closed && (line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                dispatchSseEvent(event, data);
                event = null;
                data.setLength(0);
            } else if (line.startsWith(":")) {
                // SSE 注释/心跳，忽略
            } else if (line.startsWith("event:")) {
                event = line.substring(6).strip();
            } else if (line.startsWith("data:")) {
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(line.substring(5).stripLeading());
            }
        }
        dispatchSseEvent(event, data);
    }

    private void dispatchSseEvent(String event, StringBuilder data) {
        if (data.length() == 0) {
            return;
        }
        String json = data.toString();
        // event 名一般是 message；错误事件也按 JSON 解，交给 McpClient 判断
        dispatchJson(json);
    }

    private void dispatchJson(String json) {
        if (json == null || json.isBlank()) {
            return;
        }
        try {
            Object parsed = MAPPER.readValue(json, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                sink.onMessage(asMap(map));
            } else if (parsed instanceof java.util.List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> map) {
                        sink.onMessage(asMap(map));
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[mcp:" + config.name() + "] 非法 SSE JSON：" + clip(json));
        }
    }

    private void captureSession(HttpResponse<?> response) {
        response.headers().firstValue("mcp-session-id").ifPresent(value -> {
            if (value != null && !value.isBlank()) {
                sessionId = value;
            }
        });
    }

    private void applyHeaders(HttpRequest.Builder builder) {
        if (config.headers() != null) {
            config.headers().forEach((key, value) -> {
                // OAuth 模式下 Authorization 由 token provider 动态生成，配置里的静态头让位
                if (!(oauth != null && "Authorization".equalsIgnoreCase(key))) {
                    builder.header(key, value);
                }
            });
        }
    }

    @Override
    public void close() {
        if (!closed && sessionId != null) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(2))
                        .header("Mcp-Session-Id", sessionId)
                        .DELETE();
                applyHeaders(builder);
                http.send(builder.build(), HttpResponse.BodyHandlers.discarding());
            } catch (Exception ignored) {
                // 尽力而为：server 可能已经自己退了
            }
        }
        closed = true;
        closeQuietly(eventStream);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        in.transferTo(out);
        return out.toByteArray();
    }

    private static String readSnippet(InputStream in) {
        try (in) {
            byte[] bytes = readAll(in);
            String text = new String(bytes, StandardCharsets.UTF_8).strip();
            return clip(text.isEmpty() ? "（空响应）" : text);
        } catch (IOException e) {
            return "（读取响应失败）";
        }
    }

    private static Map<String, Object> asMap(Map<?, ?> map) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        map.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
        }
    }

    private static String clip(String text) {
        return text.length() > 300 ? text.substring(0, 300) + "…" : text;
    }
}
