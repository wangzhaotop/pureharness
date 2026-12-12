package cn.codez.pureharness.web;

import cn.codez.pureharness.core.ApprovalMode;
import cn.codez.pureharness.core.Approver;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ModelConfig;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;
import cn.codez.pureharness.mcp.McpManager;
import cn.codez.pureharness.mcp.ModelSamplingHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * pureharness Web 适配层：JDK 自带 HttpServer + SSE + 静态资源。
 * <p>
 * 路由很小，刻意不引入 Spring：
 * <pre>
 * GET  /api/config
 * GET  /api/sessions
 * POST /api/sessions
 * GET  /api/sessions/{id}
 * POST /api/sessions/{id}/messages          → text/event-stream
 * POST /api/runs/{runId}/approvals/{id}     → 审批决定
 * POST /api/runs/{runId}/cancel
 * POST /api/mode
 * GET  /                                     → src/main/resources/web/index.html
 * </pre>
 */
public final class WebServer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<String> TOOL_NAMES = List.of(
            "get_time", "calculator", "fs_read", "fs_glob", "fs_grep",
            "fs_write", "fs_edit", "web_fetch", "run_command", "subagent"
    );

    private final HttpServer server;
    private final ChatModel model;
    private final SessionStore store;
    private final Workspace workspace;
    private final WebApprover approver = new WebApprover();
    private final McpManager mcp;

    private final Map<String, SessionRuntime> runtimes = new ConcurrentHashMap<>();
    private final Map<String, RunContext> runs = new ConcurrentHashMap<>();

    private volatile ApprovalMode mode = ApprovalMode.CONFIRM_CHANGES;

    public WebServer(int port, ChatModel model, SessionStore store, Workspace workspace) throws IOException {
        this.model = model;
        this.store = store;
        this.workspace = workspace;
        this.mcp = McpManager.load(workspace.root().resolve("mcp.json"),
                new ModelSamplingHandler(model));
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        this.server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "pureharness-web");
            thread.setDaemon(true);
            return thread;
        }));
        this.server.createContext("/api/", this::handleApi);
        this.server.createContext("/", this::handleStatic);
    }

    public void start() {
        server.start();
    }

    public void stop() {
        mcp.close();
        server.stop(0);
    }

    public int port() {
        return server.getAddress().getPort();
    }

    // ===== API =====

    private void handleApi(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        String path = exchange.getRequestURI().getPath();
        try {
            if ("/api/config".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, config());
                return;
            }
            if ("/api/mcp".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, mcp.status());
                return;
            }
            if ("/api/mode".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = readJson(exchange);
                ApprovalMode next = parseMode(String.valueOf(body.get("mode")));
                mode = next;
                runtimes.values().forEach(runtime -> runtime.setMode(next));
                sendJson(exchange, 200, config());
                return;
            }
            if ("/api/sessions".equals(path) && "GET".equals(method)) {
                List<Map<String, Object>> items = new ArrayList<>();
                for (Session session : store.list()) {
                    items.add(summary(session));
                }
                sendJson(exchange, 200, items);
                return;
            }
            if ("/api/sessions".equals(path) && "POST".equals(method)) {
                Session session = store.newSession();
                session.history().add(Message.system(WebPrompts.SYSTEM));
                store.save(session);
                sendJson(exchange, 200, detail(session));
                return;
            }
            if (path.startsWith("/api/sessions/") && !path.endsWith("/messages") && "GET".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length()));
                sendJson(exchange, 200, detail(store.load(id)));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/messages") && "POST".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(), path.length() - "/messages".length()));
                handleMessage(exchange, id);
                return;
            }
            if (path.startsWith("/api/runs/") && path.contains("/approvals/") && "POST".equals(method)) {
                int marker = path.indexOf("/approvals/");
                String runId = decode(path.substring("/api/runs/".length(), marker));
                String approvalId = decode(path.substring(marker + "/approvals/".length()));
                Map<String, Object> body = readJson(exchange);
                Approver.Decision decision = parseDecision(String.valueOf(body.get("decision")));
                RunContext context = runs.get(runId);
                if (context == null) {
                    sendError(exchange, 404, "run 不存在或已结束");
                    return;
                }
                context.resolveApproval(approvalId, decision);
                sendJson(exchange, 200, Map.of("ok", true, "decision", decision.name().toLowerCase(Locale.ROOT)));
                return;
            }
            if (path.startsWith("/api/runs/") && path.endsWith("/cancel") && "POST".equals(method)) {
                String runId = decode(path.substring("/api/runs/".length(), path.length() - "/cancel".length()));
                RunContext context = runs.get(runId);
                if (context != null) {
                    context.cancel();
                }
                sendJson(exchange, 200, Map.of("ok", true));
                return;
            }
            sendError(exchange, 404, "未知接口：" + method + " " + path);
        } catch (IllegalArgumentException e) {
            sendError(exchange, 400, e.getMessage());
        } catch (RuntimeException e) {
            sendError(exchange, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            exchange.close();
        }
    }

    private void handleMessage(HttpExchange exchange, String sessionId) throws IOException {
        Map<String, Object> body = readJson(exchange);
        String content = String.valueOf(body.getOrDefault("content", "")).strip();
        if (content.isEmpty()) {
            sendError(exchange, 400, "content 不能为空");
            return;
        }

        SessionRuntime runtime = runtimeFor(sessionId);
        if (!runtime.running.compareAndSet(false, true)) {
            sendError(exchange, 409, "这个会话已经有一个 run 正在执行");
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);

        SseWriter sse = new SseWriter(exchange.getResponseBody());
        String runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        RunContext context = new RunContext(runId, runtime, sse);
        runs.put(runId, context);
        WebApprover.CURRENT.set(context);

        try {
            context.emit("run.start", Map.of(
                    "runId", runId,
                    "sessionId", sessionId,
                    "tokenEstimate", runtime.tokenEstimate(),
                    "model", model.modelName()
            ));

            String answer = runtime.agent.run(content);

            // usage 是服务端返回的真值；tokenEstimate 是本地硬估。
            // 两个都发：前端优先显示真值，没有时回落到估算。
            Usage usage = runtime.agent.lastUsage();
            Map<String, Object> endPayload = new LinkedHashMap<>();
            endPayload.put("runId", runId);
            endPayload.put("content", answer == null ? "" : answer);
            endPayload.put("tokenEstimate", runtime.tokenEstimate());
            if (usage != null && usage.isPresent()) {
                endPayload.put("usage", Map.of(
                        "promptTokens", usage.promptTokens(),
                        "completionTokens", usage.completionTokens(),
                        "totalTokens", usage.totalTokens()));
            }
            context.emit("run.end", endPayload);
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            context.emit("error", Map.of("runId", runId, "message", message));
        } finally {
            runtime.running.set(false);
            try {
                runtime.save();
            } catch (RuntimeException e) {
                System.err.println("[web] 保存会话失败: " + e.getMessage());
            }
            runs.remove(runId);
            WebApprover.CURRENT.remove();
            sse.close();
        }
    }

    private SessionRuntime runtimeFor(String sessionId) {
        return runtimes.computeIfAbsent(sessionId, id -> {
            Session session = store.load(id);
            return new SessionRuntime(session, new CancellableChatModel(model), workspace, store,
                    approver, mode, mcp);
        });
    }

    // ===== DTO =====

    private Map<String, Object> config() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", model.modelName());
        out.put("modelDescription", ModelConfig.describe());
        out.put("mock", !ModelConfig.isConfigured());
        out.put("workspace", workspace.root().toString());
        out.put("approvalMode", switch (mode) {
            case CONFIRM_CHANGES -> "confirm";
            case AUTO -> "auto";
            case FULL_ACCESS -> "full";
        });
        out.put("compactThreshold", ModelConfig.compactThreshold());
        out.put("compactKeepRecent", ModelConfig.compactKeepRecent());
        List<String> tools = new ArrayList<>(TOOL_NAMES);
        tools.addAll(mcp.toolNames());
        out.put("tools", tools);
        return out;
    }

    private Map<String, Object> summary(Session session) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", session.id());
        out.put("title", title(session));
        int messageCount = 0;
        for (Message message : session.history()) {
            if (!Message.SYSTEM.equals(message.role())) {
                messageCount++;
            }
        }
        out.put("messageCount", messageCount);
        out.put("createdAt", session.createdAt());
        out.put("updatedAt", session.updatedAt());
        out.put("tokenEstimate", cn.codez.pureharness.core.TokenEstimator.estimate(session.history()));
        return out;
    }

    private Map<String, Object> detail(Session session) {
        Map<String, Object> out = summary(session);
        List<Map<String, Object>> messages = new ArrayList<>();
        for (Message message : session.history()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.role());
            item.put("content", message.content());
            if (!message.toolCalls().isEmpty()) {
                List<Map<String, Object>> calls = new ArrayList<>();
                for (ToolCall call : message.toolCalls()) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("id", call.id());
                    entry.put("name", call.name());
                    entry.put("arguments", call.arguments());
                    calls.add(entry);
                }
                item.put("toolCalls", calls);
            }
            if (message.toolCallId() != null) {
                item.put("toolCallId", message.toolCallId());
            }
            // 历史会话也能看到"那次跑了多少"——usage 是存盘时单独补的，不是协议字段
            Usage stored = message.usage();
            if (stored != null && stored.isPresent()) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("promptTokens", stored.promptTokens());
                u.put("completionTokens", stored.completionTokens());
                u.put("totalTokens", stored.totalTokens());
                item.put("usage", u);
            }
            messages.add(item);
        }
        out.put("messages", messages);
        return out;
    }

    private String title(Session session) {
        for (Message message : session.history()) {
            if (Message.USER.equals(message.role()) && !message.content().isBlank()) {
                String text = message.content().replaceAll("\\s+", " ").strip();
                return text.length() > 32 ? text.substring(0, 32) + "…" : text;
            }
        }
        return "新会话";
    }

    // ===== helpers =====

    private static ApprovalMode parseMode(String raw) {
        return switch (raw == null ? "" : raw.toLowerCase(Locale.ROOT)) {
            case "confirm", "confirm_changes", "确认" -> ApprovalMode.CONFIRM_CHANGES;
            case "auto", "自主" -> ApprovalMode.AUTO;
            case "full", "full_access", "完全" -> ApprovalMode.FULL_ACCESS;
            default -> throw new IllegalArgumentException("未知审批档位：" + raw);
        };
    }

    private static Approver.Decision parseDecision(String raw) {
        return switch (raw == null ? "" : raw.toLowerCase(Locale.ROOT)) {
            case "allow", "yes", "批准" -> Approver.Decision.ALLOW;
            case "always", "本次会话都批准" -> Approver.Decision.ALWAYS;
            case "deny", "no", "拒绝" -> Approver.Decision.DENY;
            default -> throw new IllegalArgumentException("未知审批决定：" + raw);
        };
    }

    private static Map<String, Object> readJson(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        if (bytes.length == 0) {
            return Map.of();
        }
        return MAPPER.readValue(bytes, new com.fasterxml.jackson.core.type.TypeReference<>() { });
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, Map.of("error", message == null ? "unknown" : message));
    }

    // ===== static files =====

    private void handleStatic(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path == null || path.isBlank() || "/".equals(path)) {
            path = "/index.html";
        }
        if (path.contains("..")) {
            sendError(exchange, 400, "非法路径");
            exchange.close();
            return;
        }

        byte[] bytes = readResource("/web" + path);
        if (bytes == null && !path.contains(".")) {
            // SPA fallback：/ 之外的页面路径都交给前端
            bytes = readResource("/web/index.html");
        }
        if (bytes == null) {
            sendError(exchange, 404, "资源不存在：" + path);
            exchange.close();
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", contentType(path));
        exchange.getResponseHeaders().set("Cache-Control", path.contains("/assets/") ? "public, max-age=31536000, immutable" : "no-cache");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static byte[] readResource(String path) {
        try (InputStream in = WebServer.class.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            in.transferTo(out);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".json")) return "application/json; charset=utf-8";
        if (path.endsWith(".webmanifest")) return "application/manifest+json; charset=utf-8";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".woff2")) return "font/woff2";
        if (path.endsWith(".woff")) return "font/woff";
        return "application/octet-stream";
    }
}
