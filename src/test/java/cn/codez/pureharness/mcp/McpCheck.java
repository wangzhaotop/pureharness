package cn.codez.pureharness.mcp;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.tools.SubAgentTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.MockChatModel;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * MCP 接入验收。
 * <p>
 * 覆盖：stdio、Streamable HTTP + OAuth、资源/提示词、tools/list_changed、
 * sampling 反向调用、lazy 工具加载、子代理注入。
 * 全部打本地假 server，不联网、不需要 API key。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static int passed;
    private static int failed;
    private static final AtomicInteger tokenRequests = new AtomicInteger();

    private McpCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-mcp");
        try {
            runStdio(temp);
            runLazy(temp);
            runHttp(temp);
            runMissingConfig(temp);
            runBadServer(temp);
        } finally {
            deleteRecursively(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ============================================================
    // ① stdio：握手 / 分页 / 工具 / 资源 / 提示词 / 通知
    // ============================================================

    private static void runStdio(Path temp) throws Exception {
        System.out.println("McpCheck —— stdio + tools + resources + prompts + notifications");
        Path config = temp.resolve("mcp.json");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");

        writeConfig(config, Map.of("mcpServers", Map.of(
                "test", Map.of(
                        "command", java,
                        "args", List.of("-cp", classpath, "cn.codez.pureharness.mcp.McpTestServer"),
                        "risk", "medium",
                        "sampling", true
                )
        )));

        McpManager manager = McpManager.load(config,
                new ModelSamplingHandler(new MockChatModel().thenReply("sampled-text")));
        try {
            System.out.println();
            System.out.println("① stdio server");
            check("配置文件被识别", manager.configured());
            Map<String, Object> status = manager.status();
            List<Map<String, Object>> servers = servers(status);
            check("连上 1 个 server", servers.size() == 1);
            Map<String, Object> server = servers.get(0);
            check("server 状态 connected", Boolean.TRUE.equals(server.get("connected")));
            check("transport = stdio", "stdio".equals(server.get("transport")));
            List<?> remoteTools = (List<?>) server.get("tools");
            check("tools/list 分页合并了两个工具",
                    remoteTools.contains("echo") && remoteTools.contains("fail"));
            check("resources 计数 = 1", ((Number) server.get("resources")).intValue() == 1);
            check("prompts 计数 = 1", ((Number) server.get("prompts")).intValue() == 1);

            ToolRegistry registry = new ToolRegistry();
            manager.attach(registry);

            Tool echo = registry.get("mcp__test__echo");
            check("注册 mcp__test__echo", echo != null);
            check("调用回显", echo != null && echo.execute(Map.of("msg", "hi")).contains("echo:hi"));

            Tool fail = registry.get("mcp__test__fail");
            check("isError 转成 [MCP 错误]", fail != null
                    && fail.execute(Map.of()).startsWith("[MCP 错误]"));

            Tool listResources = registry.get("mcp__test__list_resources");
            check("资源列表工具", listResources != null
                    && listResources.execute(Map.of()).contains("demo"));
            Tool readResource = registry.get("mcp__test__read_resource");
            check("读取资源", readResource != null
                    && readResource.execute(Map.of("uri", "file:///demo.txt")).contains("hello resource"));

            Tool listPrompts = registry.get("mcp__test__list_prompts");
            check("提示词列表工具", listPrompts != null
                    && listPrompts.execute(Map.of()).contains("greet"));
            Tool getPrompt = registry.get("mcp__test__get_prompt");
            check("获取提示词", getPrompt != null
                    && getPrompt.execute(Map.of(
                    "name", "greet",
                    "arguments", Map.of("name", "Alma")
            )).contains("你好，Alma"));

            Tool askSampling = registry.get("mcp__test__ask_sampling");
            check("sampling 反向调用模型", askSampling != null
                    && askSampling.execute(Map.of()).contains("sampled:sampled-text"));

            Tool notify = registry.get("mcp__test__notify_change");
            notify.execute(Map.of());
            Thread.sleep(400);
            check("处理 notifications/tools/list_changed", manager.notificationCount() >= 1);

            System.out.println();
            System.out.println("② 对外工具名");
            List<String> names = manager.toolNames();
            check("工具名带 server 命名空间", names.contains("mcp__test__echo"));
            check("元工具也进清单", names.contains("mcp__test__list_resources"));
            check("tools() 可供子代理注入", manager.tools().stream()
                    .anyMatch(tool -> "mcp__test__echo".equals(tool.name())));

            testSubAgent(manager, temp);
        } finally {
            manager.close();
        }
    }

    /** 子代理默认只有本地工具，extraTools(mcp::tools) 之后应该能调 MCP。 */
    private static void testSubAgent(McpManager manager, Path temp) {
        System.out.println();
        System.out.println("② 子代理注入 MCP 工具");
        MockChatModel mainScript = new MockChatModel("main")
                .thenToolCall("c1", "task", "{\"prompt\":\"用 echo 工具回显 hi\"}")
                .thenReply("done");
        MockChatModel subScript = new MockChatModel("sub")
                .thenToolCall("s1", "mcp__test__echo", "{\"msg\":\"hi\"}")
                .thenReply("echoed");

        RoutingModel router = new RoutingModel(mainScript, subScript);
        SubAgentTool sub = new SubAgentTool(router, new Workspace(temp))
                .extraTools(manager::tools);
        AgentLoop loop = new AgentLoop(router, new ToolRegistry().register(sub), 5);
        loop.run("派个子代理");

        check("子代理能调用 MCP 工具", loop.history().stream()
                .anyMatch(message -> message.content() != null
                        && message.content().contains("echoed")));
    }

    private static final class RoutingModel implements ChatModel {

        private final MockChatModel main;
        private final MockChatModel sub;

        RoutingModel(MockChatModel main, MockChatModel sub) {
            this.main = main;
            this.sub = sub;
        }

        @Override
        public String modelName() {
            return "router";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            boolean isSub = messages.stream().anyMatch(message ->
                    Message.SYSTEM.equals(message.role())
                            && message.content() != null
                            && message.content().contains("独立的执行者"));
            return (isSub ? sub : main).chat(messages, tools);
        }
    }

    // ============================================================
    // ② lazy 工具加载：只暴露 list/describe/call
    // ============================================================

    private static void runLazy(Path temp) throws Exception {
        System.out.println();
        System.out.println("② lazy 工具加载");
        Path config = temp.resolve("mcp-lazy.json");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        writeConfig(config, Map.of("mcpServers", Map.of(
                "lazy", Map.of(
                        "command", java,
                        "args", List.of("-cp", classpath, "cn.codez.pureharness.mcp.McpTestServer"),
                        "toolLoading", "lazy",
                        "risk", "low"
                )
        )));

        McpManager manager = McpManager.load(config);
        try {
            Map<String, Object> server = servers(manager.status()).get(0);
            check("lazy 模式标记", "lazy".equals(server.get("toolLoading")));
            check("lazy 模式仍能连接", Boolean.TRUE.equals(server.get("connected")));

            ToolRegistry registry = new ToolRegistry();
            manager.attach(registry);
            check("暴露 list_tools", registry.get("mcp__lazy__list_tools") != null);
            check("暴露 describe_tool", registry.get("mcp__lazy__describe_tool") != null);
            check("暴露 call_tool", registry.get("mcp__lazy__call_tool") != null);
            check("不再直接暴露 echo", registry.get("mcp__lazy__echo") == null);

            Tool list = registry.get("mcp__lazy__list_tools");
            check("list_tools 返回清单", list != null
                    && list.execute(Map.of()).contains("echo"));

            Tool describe = registry.get("mcp__lazy__describe_tool");
            String schema = describe == null ? "" : describe.execute(Map.of("name", "echo"));
            check("describe_tool 返回 schema", schema.contains("inputSchema") || schema.contains("\"msg\""));

            Tool call = registry.get("mcp__lazy__call_tool");
            check("call_tool 能直接调用", call != null
                    && call.execute(Map.of(
                    "name", "echo",
                    "arguments", Map.of("msg", "hi")
            )).contains("echo:hi"));
        } finally {
            manager.close();
        }
    }

    // ============================================================
    // ③ Streamable HTTP
    // ============================================================

    private static void runHttp(Path temp) throws Exception {
        System.out.println();
        System.out.println("③ Streamable HTTP + OAuth");
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/mcp", McpCheck::handleHttp);
        http.createContext("/token", McpCheck::handleToken);
        http.start();
        try {
            String base = "http://127.0.0.1:" + http.getAddress().getPort();
            Path config = temp.resolve("mcp-http.json");
            writeConfig(config, Map.of("mcpServers", Map.of(
                    "remote", Map.of(
                            "url", base + "/mcp",
                            "risk", "low",
                            "oauth", Map.of(
                                    "grant", "client_credentials",
                                    "tokenUrl", base + "/token",
                                    "clientId", "test-client",
                                    "clientSecret", "test-secret",
                                    "scopes", List.of("mcp.read"),
                                    "cacheTokens", false
                            )
                    )
            )));

            McpManager manager = McpManager.load(config);
            try {
                Map<String, Object> server = servers(manager.status()).get(0);
                check("HTTP server connected", Boolean.TRUE.equals(server.get("connected")));
                check("transport = http", "http".equals(server.get("transport")));
                check("OAuth 配置生效", Boolean.TRUE.equals(server.get("oauth")));
                check("token 端点被调用", tokenRequests.get() >= 1);
                check("HTTP tools/list", ((List<?>) server.get("tools")).contains("http_echo"));

                ToolRegistry registry = new ToolRegistry();
                manager.attach(registry);
                Tool echo = registry.get("mcp__remote__http_echo");
                check("HTTP 工具注册", echo != null);
                check("SSE 响应能解析", echo != null
                        && echo.execute(Map.of("msg", "ok")).contains("http:ok"));
            } finally {
                manager.close();
            }
        } finally {
            http.stop(0);
        }
    }

    /** 简易 Streamable HTTP MCP server：POST JSON-RPC，响应可以是 JSON 或 SSE。 */
    private static void handleHttp(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        if ("DELETE".equalsIgnoreCase(method)) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }

        byte[] body = exchange.getRequestBody().readAllBytes();
        if (body.length == 0) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        Map<String, Object> message = MAPPER.readValue(body, MAP_TYPE);
        Object id = message.get("id");
        String rpcMethod = String.valueOf(message.get("method"));
        Map<String, Object> params = map(message.get("params"));

        if (!"Bearer oauth-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            sendJson(exchange, 401, Map.of(
                    "jsonrpc", "2.0",
                    "id", id == null ? "" : id,
                    "error", Map.of("code", -32001, "message", "未授权")));
            return;
        }

        if ("initialize".equals(rpcMethod)) {
            exchange.getResponseHeaders().add("Mcp-Session-Id", "test-session");
            sendJson(exchange, Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of(
                            "protocolVersion", "2025-06-18",
                            "capabilities", Map.of("tools", Map.of("listChanged", true)),
                            "serverInfo", Map.of("name", "http-test-server", "version", "1.0"))));
            return;
        }
        if ("notifications/initialized".equals(rpcMethod) || "notifications/cancelled".equals(rpcMethod)) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        if (!"test-session".equals(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"))) {
            sendJson(exchange, Map.of("jsonrpc", "2.0", "id", id,
                    "error", Map.of("code", -32000, "message", "缺少 Mcp-Session-Id")));
            return;
        }

        switch (rpcMethod) {
            case "tools/list" -> sendJson(exchange, Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "result", Map.of("tools", List.of(Map.of(
                            "name", "http_echo",
                            "description", "HTTP 回显",
                            "inputSchema", Map.of(
                                    "type", "object",
                                    "properties", Map.of("msg", Map.of("type", "string")),
                                    "required", List.of("msg")))))));
            case "tools/call" -> {
                String tool = String.valueOf(params.get("name"));
                Map<String, Object> arguments = map(params.get("arguments"));
                Object result = Map.of(
                        "content", List.of(Map.of(
                                "type", "text",
                                "text", "http:" + arguments.getOrDefault("msg", ""))),
                        "isError", false);
                sendSse(exchange, Map.of("jsonrpc", "2.0", "id", id, "result", result));
            }
            default -> sendJson(exchange, Map.of("jsonrpc", "2.0", "id", id,
                    "error", Map.of("code", -32601, "message", "Method not found")));
        }
    }

    // ============================================================
    // ④ 容错
    // ============================================================

    private static void runMissingConfig(Path temp) {
        System.out.println();
        System.out.println("④ 配置文件不存在");
        McpManager manager = McpManager.load(temp.resolve("no-such-mcp.json"));
        try {
            check("不抛异常", !manager.configured());
            check("server 列表为空", servers(manager.status()).isEmpty());
        } finally {
            manager.close();
        }
    }

    private static void runBadServer(Path temp) throws Exception {
        System.out.println();
        System.out.println("⑤ 坏 server 不拖垮管理器");
        Path config = temp.resolve("mcp-bad.json");
        writeConfig(config, Map.of("mcpServers", Map.of(
                "bad", Map.of("command", "definitely-not-a-real-command-xyz"))));
        McpManager manager = McpManager.load(config);
        try {
            Map<String, Object> server = servers(manager.status()).get(0);
            check("坏 server 被标记为未连接", !Boolean.TRUE.equals(server.get("connected")));
            check("错误信息不为空", !String.valueOf(server.get("error")).isBlank());
        } finally {
            manager.close();
        }
    }

    // ============================================================
    // 工具
    // ============================================================

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> servers(Map<String, Object> status) {
        Object value = status.get("servers");
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private static void writeConfig(Path path, Map<String, Object> value) throws IOException {
        Files.writeString(path, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value),
                StandardCharsets.UTF_8);
    }

    private static void handleToken(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> form = parseForm(body);
        if (!"client_credentials".equals(form.get("grant_type"))) {
            sendJson(exchange, 400, Map.of("error", "unsupported_grant_type"));
            return;
        }
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("test-client:test-secret".getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            sendJson(exchange, 401, Map.of("error", "invalid_client"));
            return;
        }
        tokenRequests.incrementAndGet();
        sendJson(exchange, Map.of(
                "access_token", "oauth-token",
                "token_type", "Bearer",
                "expires_in", 3600));
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> out = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return out;
        }
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            out.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static void sendJson(HttpExchange exchange, Map<String, Object> value) throws IOException {
        sendJson(exchange, 200, value);
    }

    private static void sendJson(HttpExchange exchange, int status, Map<String, Object> value)
            throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sendSse(HttpExchange exchange, Map<String, Object> value) throws IOException {
        String payload = "event: message\ndata: " + MAPPER.writeValueAsString(value) + "\n\n";
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> out = new LinkedHashMap<>();
            source.forEach((key, item) -> out.put(String.valueOf(key), item));
            return out;
        }
        return Map.of();
    }

    private static void deleteRecursively(Path path) {
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
        }
    }

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  ✓ " + label);
        } else {
            failed++;
            System.out.println("  ✗ " + label);
        }
    }
}
