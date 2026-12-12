package cn.codez.pureharness.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * MCP 客户端：JSON-RPC 2.0 数据层。
 * <p>
 * 负责三件事：
 * <ol>
 *   <li><b>握手</b>：initialize 协商版本和能力 → notifications/initialized</li>
 *   <li><b>请求</b>：每个请求一个 id，用 {@link CompletableFuture} 挂起，
 *       由传输层的读线程（stdio）或响应回调（HTTP）唤醒；带超时</li>
 *   <li><b>发现</b>：tools/resources/prompts 的 list 都支持 cursor 分页</li>
 * </ol>
 * 传输层只管管道，这里才是协议语义所在。stdio 的服务器通知、服务器主动请求
 * （ping、roots/list）都在 {@link #handleMessage} 里处理。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpClient implements AutoCloseable {

    public static final String PROTOCOL_VERSION = "2025-06-18";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final java.time.Duration INIT_TIMEOUT = java.time.Duration.ofSeconds(30);
    private static final java.time.Duration LIST_TIMEOUT = java.time.Duration.ofSeconds(30);
    private static final java.time.Duration CALL_TIMEOUT = java.time.Duration.ofSeconds(60);

    private final McpServerConfig config;
    private final McpTransport transport;
    private final OAuthTokenProvider oauth;
    private final McpSamplingHandler sampling;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();
    private final List<Consumer<Map<String, Object>>> notificationHandlers = new ArrayList<>();

    private volatile Map<String, Object> capabilities = Map.of();
    private volatile Map<String, Object> serverInfo = Map.of();
    private volatile boolean closed;

    private McpClient(McpServerConfig config, McpTransport transport,
                      OAuthTokenProvider oauth, McpSamplingHandler sampling) {
        this.config = config;
        this.transport = transport;
        this.oauth = oauth;
        this.sampling = sampling;
    }

    public static McpClient connect(McpServerConfig config) throws Exception {
        return connect(config, null, null);
    }

    /** 建立一个已握手的连接。失败时会把子进程/HTTP 会话关掉，不留垃圾。 */
    public static McpClient connect(McpServerConfig config, OAuthTokenProvider oauth,
                                    McpSamplingHandler sampling) throws Exception {
        McpTransport transport = config.isHttp()
                ? new HttpTransport(config, oauth)
                : new StdioTransport(config);
        McpClient client = new McpClient(config, transport, oauth, sampling);
        try {
            transport.connect(client::handleMessage);
            client.initialize();
            transport.openEventStream();
            return client;
        } catch (Exception e) {
            transport.close();
            throw e;
        }
    }

    public String serverName() {
        return config.name();
    }

    public String serverLabel() {
        Object name = serverInfo.get("name");
        return name == null ? config.name() : String.valueOf(name);
    }

    public Map<String, Object> capabilities() {
        return capabilities;
    }

    public boolean alive() {
        return !closed;
    }

    public void onNotification(Consumer<Map<String, Object>> handler) {
        if (handler != null) {
            notificationHandlers.add(handler);
        }
    }

    // ============================================================
    // 握手与请求
    // ============================================================

    private void initialize() throws Exception {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", PROTOCOL_VERSION);
        params.put("capabilities", Map.of(
                "tools", Map.of("listChanged", true),
                "resources", Map.of("listChanged", true),
                "prompts", Map.of("listChanged", true)
        ));
        params.put("clientInfo", Map.of("name", "pureharness", "version", "1.0"));

        Map<String, Object> result = request("initialize", params, INIT_TIMEOUT);
        capabilities = map(result.get("capabilities"));
        serverInfo = map(result.get("serverInfo"));

        Object version = result.get("protocolVersion");
        String agreed = version == null ? PROTOCOL_VERSION : String.valueOf(version);
        // 服务端可以回一个它能支持的版本；我们按它回的版本继续，方便兼容老 server
        if (!agreed.isBlank()) {
            transport.setProtocolVersion(agreed);
        }
        notify("notifications/initialized");
    }

    private Map<String, Object> request(String method, Map<String, Object> params,
                                        java.time.Duration timeout) throws Exception {
        int id = nextId.getAndIncrement();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("jsonrpc", "2.0");
            message.put("id", id);
            message.put("method", method);
            if (params != null) {
                message.put("params", params);
            }
            transport.send(message);
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("MCP 请求超时（" + timeout.toSeconds() + "s）：" + method, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("MCP 请求被中断：" + method, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw new IOException("MCP 请求失败：" + method, cause);
        } finally {
            pending.remove(id);
        }
    }

    private void notify(String method) throws IOException {
        try {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("jsonrpc", "2.0");
            message.put("method", method);
            transport.send(message);
        } catch (Exception e) {
            throw new IOException("MCP 通知发送失败：" + method, e);
        }
    }

    /** 统一处理所有入站消息：响应、服务器请求、通知。 */
    private void handleMessage(Map<String, Object> message) {
        Object id = message.get("id");
        String method = str(message.get("method"));

        // 服务器发来的请求（有 id 也有 method）：ping / sampling
        if (id != null && method != null) {
            handleServerRequest(message, id, method);
            return;
        }

        // 响应：有 id，没有 method
        if (id != null) {
            int requestId;
            try {
                requestId = Integer.parseInt(String.valueOf(id));
            } catch (NumberFormatException e) {
                return;
            }
            CompletableFuture<Map<String, Object>> future = pending.get(requestId);
            if (future == null) {
                return;
            }
            Object error = message.get("error");
            if (error != null) {
                Map<String, Object> err = map(error);
                future.completeExceptionally(new McpException(
                        intOf(err.get("code"), -1),
                        String.valueOf(err.getOrDefault("message", "MCP 错误"))));
                return;
            }
            future.complete(map(message.get("result")));
            return;
        }

        // 通知：没有 id，只有 method。
        // 必须异步处理——stdio 的读线程就是在这里回调的，如果处理器里再发一个
        // tools/list 并同步等响应，读线程会等一个自己永远读不到的回包。
        if (method != null) {
            Thread handler = new Thread(() -> {
                for (Consumer<Map<String, Object>> consumer : notificationHandlers) {
                    try {
                        consumer.accept(message);
                    } catch (RuntimeException e) {
                        System.err.println("[mcp:" + config.name() + "] 通知处理器异常：" + e.getMessage());
                    }
                }
            }, "mcp-" + config.name() + "-notify");
            handler.setDaemon(true);
            handler.start();
        }
    }

    private void handleServerRequest(Map<String, Object> message, Object id, String method) {
        if ("sampling/createMessage".equals(method)) {
            if (!config.sampling() || sampling == null) {
                sendError(id, -32601, "未启用 sampling（在 mcp.json 里设 sampling: true）");
                return;
            }
            // 采样要跑一次模型，可能几十秒，不能阻塞 stdio 读线程
            Thread worker = new Thread(() -> {
                try {
                    Map<String, Object> params = map(message.get("params"));
                    String text = sampling.createMessage(config.name(), params);
                    sendResult(id, Map.of(
                            "role", "assistant",
                            "content", Map.of("type", "text", "text", text),
                            "model", "pureharness"
                    ));
                } catch (Exception e) {
                    sendError(id, -32603, "sampling 失败：" + e.getMessage());
                }
            }, "mcp-" + config.name() + "-sampling");
            worker.setDaemon(true);
            worker.start();
            return;
        }
        if ("ping".equals(method)) {
            sendResult(id, Map.of());
        } else if ("roots/list".equals(method)) {
            sendResult(id, Map.of("roots", List.of()));
        } else {
            sendError(id, -32601, "不支持的方法：" + method);
        }
    }

    private void sendResult(Object id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        sendResponse(response);
    }

    private void sendError(Object id, int code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", Map.of("code", code, "message", message));
        sendResponse(response);
    }

    private void sendResponse(Map<String, Object> response) {
        try {
            transport.send(response);
        } catch (Exception e) {
            System.err.println("[mcp:" + config.name() + "] 回复服务器请求失败：" + e.getMessage());
        }
    }

    // ============================================================
    // Tools
    // ============================================================

    public record ToolInfo(String name, String description, Map<String, Object> inputSchema) {
    }

    public List<ToolInfo> listTools() throws Exception {
        List<ToolInfo> result = new ArrayList<>();
        for (Map<String, Object> item : listAll("tools/list", "tools")) {
            String name = str(item.get("name"));
            if (name == null || name.isBlank()) {
                continue;
            }
            result.add(new ToolInfo(
                    name,
                    str(item.getOrDefault("description", "")),
                    map(item.get("inputSchema"))
            ));
        }
        return result;
    }

    /**
     * tools/call。MCP 的 content 是数组，可能混着 text/image/resource。
     * 文本直接拼接；非文本给一个占位描述，别把 base64 倒进上下文。
     */
    public String callTool(String name, Map<String, Object> arguments) throws Exception {
        Map<String, Object> result = request("tools/call", Map.of(
                "name", name,
                "arguments", arguments == null ? Map.of() : arguments
        ), CALL_TIMEOUT);
        return renderToolResult(result);
    }

    private String renderToolResult(Map<String, Object> result) throws Exception {
        StringBuilder out = new StringBuilder();
        Object content = result.get("content");
        if (content instanceof List<?> parts) {
            for (Object part : parts) {
                Map<String, Object> item = map(part);
                String type = str(item.getOrDefault("type", ""));
                switch (type) {
                    case "text" -> append(out, str(item.get("text")));
                    case "image" -> append(out, "[图片 " + str(item.getOrDefault("mimeType", "image"))
                            + "，base64 " + length(item.get("data")) + " 字符]");
                    case "audio" -> append(out, "[音频 " + str(item.getOrDefault("mimeType", "audio"))
                            + "，base64 " + length(item.get("data")) + " 字符]");
                    case "resource" -> {
                        Map<String, Object> resource = map(item.get("resource"));
                        String text = str(resource.get("text"));
                        if (text != null) {
                            append(out, text);
                        } else {
                            append(out, "[资源 " + str(resource.getOrDefault("uri", "?")) + "]");
                        }
                    }
                    case "resource_link" -> append(out, "[资源链接 " + str(item.getOrDefault("uri", "?")) + "]");
                    default -> {
                        String text = str(item.get("text"));
                        if (text != null) {
                            append(out, text);
                        }
                    }
                }
            }
        }
        if (out.length() == 0 && result.get("structuredContent") != null) {
            out.append(MAPPER.writeValueAsString(result.get("structuredContent")));
        }
        boolean isError = Boolean.TRUE.equals(result.get("isError"));
        String text = out.length() == 0 ? "（空结果）" : out.toString();
        return isError ? "[MCP 错误] " + text : text;
    }

    // ============================================================
    // Resources / Prompts
    // ============================================================

    public record ResourceInfo(String uri, String name, String description, String mimeType) {
    }

    public record PromptInfo(String name, String description, List<String> arguments) {
    }

    public List<ResourceInfo> listResources() throws Exception {
        List<ResourceInfo> result = new ArrayList<>();
        for (Map<String, Object> item : listAll("resources/list", "resources")) {
            result.add(new ResourceInfo(
                    str(item.get("uri")),
                    str(item.get("name")),
                    str(item.getOrDefault("description", "")),
                    str(item.getOrDefault("mimeType", ""))
            ));
        }
        return result;
    }

    public String readResource(String uri) throws Exception {
        Map<String, Object> result = request("resources/read", Map.of("uri", uri), LIST_TIMEOUT);
        StringBuilder out = new StringBuilder();
        Object contents = result.get("contents");
        if (contents instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> content = map(item);
                String text = str(content.get("text"));
                if (text != null) {
                    append(out, text);
                } else if (content.get("blob") != null) {
                    append(out, "[二进制资源 " + str(content.getOrDefault("mimeType", "application/octet-stream"))
                            + "，base64 " + length(content.get("blob")) + " 字符]");
                }
            }
        }
        return out.length() == 0 ? "（资源为空）" : out.toString();
    }

    public List<PromptInfo> listPrompts() throws Exception {
        List<PromptInfo> result = new ArrayList<>();
        for (Map<String, Object> item : listAll("prompts/list", "prompts")) {
            List<String> arguments = new ArrayList<>();
            if (item.get("arguments") instanceof List<?> list) {
                for (Object arg : list) {
                    Map<String, Object> a = map(arg);
                    String name = str(a.get("name"));
                    if (name != null) {
                        arguments.add(name + (Boolean.TRUE.equals(a.get("required")) ? "（必填）" : "（可选）"));
                    }
                }
            }
            result.add(new PromptInfo(
                    str(item.get("name")),
                    str(item.getOrDefault("description", "")),
                    arguments
            ));
        }
        return result;
    }

    public String getPrompt(String name, Map<String, Object> arguments) throws Exception {
        Map<String, Object> result = request("prompts/get", Map.of(
                "name", name,
                "arguments", arguments == null ? Map.of() : arguments
        ), LIST_TIMEOUT);
        StringBuilder out = new StringBuilder();
        Object messages = result.get("messages");
        if (messages instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> message = map(item);
                Map<String, Object> content = map(message.get("content"));
                String text = str(content.get("text"));
                if (text != null) {
                    append(out, str(message.getOrDefault("role", "user")) + ": " + text);
                }
            }
        }
        return out.length() == 0 ? "（提示词为空）" : out.toString();
    }

    /** 所有 list 方法共享的分页逻辑：cursor 为空就结束。 */
    private List<Map<String, Object>> listAll(String method, String field) throws Exception {
        List<Map<String, Object>> result = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> params = cursor == null ? Map.of() : Map.of("cursor", cursor);
            Map<String, Object> page = request(method, params, LIST_TIMEOUT);
            Object items = page.get(field);
            if (items instanceof List<?> list) {
                for (Object item : list) {
                    result.add(map(item));
                }
            }
            Object next = page.get("nextCursor");
            cursor = next == null || String.valueOf(next).isBlank() ? null : String.valueOf(next);
        } while (cursor != null);
        return result;
    }

    // ============================================================
    // 关闭与工具方法
    // ============================================================

    @Override
    public void close() {
        closed = true;
        transport.close();
        for (CompletableFuture<Map<String, Object>> future : pending.values()) {
            future.completeExceptionally(new IOException("MCP 连接已关闭"));
        }
        pending.clear();
    }

    public static final class McpException extends IOException {
        private final int code;

        public McpException(int code, String message) {
            super("MCP 错误 " + code + "：" + message);
            this.code = code;
        }

        public int code() {
            return code;
        }
    }

    private static void append(StringBuilder out, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (out.length() > 0) {
            out.append('\n');
        }
        out.append(text);
    }

    private static int length(Object value) {
        return value == null ? 0 : String.valueOf(value).length();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> out = new LinkedHashMap<>();
            source.forEach((key, item) -> out.put(String.valueOf(key), item));
            return out;
        }
        return Map.of();
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception e) {
            return fallback;
        }
    }
}
