package cn.codez.pureharness.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 测试用的最小 MCP Server（stdio）。只实现协议，不实现业务。
 * <p>
 * 故意做了两件“真实 server 会做、客户端必须处理”的事：
 * <ul>
 *   <li>tools/list 分页：第一页带 nextCursor，第二页才返回第二个工具</li>
 *   <li>一个工具能主动发 notifications/tools/list_changed</li>
 * </ul>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpTestServer {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static BufferedWriter out;
    private static BufferedReader in;

    public static void main(String[] args) throws Exception {
        in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        out = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));

        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            Map<String, Object> message;
            try {
                message = MAPPER.readValue(line, MAP_TYPE);
            } catch (Exception e) {
                continue;
            }
            Object id = message.get("id");
            String method = message.get("method") == null ? null : String.valueOf(message.get("method"));
            if (method == null) {
                continue;
            }
            switch (method) {
                case "initialize" -> reply(id, Map.of(
                        "protocolVersion", "2025-06-18",
                        "capabilities", Map.of(
                                "tools", Map.of("listChanged", true),
                                "resources", Map.of("listChanged", true),
                                "prompts", Map.of("listChanged", true)),
                        "serverInfo", Map.of("name", "mcp-test-server", "version", "1.0")));
                case "notifications/initialized" -> {
                    // 通知不需要回
                }
                case "ping" -> reply(id, Map.of());
                case "tools/list" -> toolsList(id, message);
                case "tools/call" -> toolsCall(id, message);
                case "resources/list" -> reply(id, Map.of("resources", List.of(Map.of(
                        "uri", "file:///demo.txt",
                        "name", "demo",
                        "description", "演示资源",
                        "mimeType", "text/plain"))));
                case "resources/read" -> reply(id, Map.of("contents", List.of(Map.of(
                        "uri", "file:///demo.txt",
                        "mimeType", "text/plain",
                        "text", "hello resource"))));
                case "prompts/list" -> reply(id, Map.of("prompts", List.of(Map.of(
                        "name", "greet",
                        "description", "打招呼",
                        "arguments", List.of(Map.of("name", "name", "required", true))))));
                case "prompts/get" -> {
                    Map<String, Object> params = map(message.get("params"));
                    Map<String, Object> arguments = map(params.get("arguments"));
                    Object name = arguments.getOrDefault("name", "world");
                    reply(id, Map.of("messages", List.of(Map.of(
                            "role", "user",
                            "content", Map.of("type", "text", "text", "你好，" + name)))));
                }
                default -> error(id, -32601, "Method not found");
            }
        }
    }

    private static void toolsList(Object id, Map<String, Object> message) throws Exception {
        Map<String, Object> params = map(message.get("params"));
        String cursor = params.get("cursor") == null ? null : String.valueOf(params.get("cursor"));
        if (cursor == null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("tools", List.of(tool("echo", "回显一条消息",
                    Map.of("type", "object",
                            "properties", Map.of("msg", Map.of("type", "string", "description", "要回显的内容")),
                            "required", List.of("msg")))));
            result.put("nextCursor", "page2");   // 强制客户端走分页
            reply(id, result);
        } else {
            reply(id, Map.of("tools", List.of(
                    tool("fail", "总是返回错误", Map.of(
                            "type", "object",
                            "properties", Map.of())),
                    tool("notify_change", "发一次 tools/list_changed 通知", Map.of(
                            "type", "object",
                            "properties", Map.of())),
                    tool("ask_sampling", "反向请求模型跑一次 sampling", Map.of(
                            "type", "object",
                            "properties", Map.of()))
            )));
        }
    }

    private static void toolsCall(Object id, Map<String, Object> message) throws Exception {
        Map<String, Object> params = map(message.get("params"));
        String name = String.valueOf(params.get("name"));
        Map<String, Object> arguments = map(params.get("arguments"));
        switch (name) {
            case "echo" -> reply(id, Map.of("content", List.of(Map.of(
                    "type", "text",
                    "text", "echo:" + arguments.getOrDefault("msg", "")))));
            case "fail" -> reply(id, Map.of(
                    "content", List.of(Map.of("type", "text", "text", "boom")),
                    "isError", true));
            case "notify_change" -> {
                notify("notifications/tools/list_changed");
                reply(id, Map.of("content", List.of(Map.of("type", "text", "text", "notified"))));
            }
            case "ask_sampling" -> askSampling(id);
            default -> error(id, -32602, "Unknown tool: " + name);
        }
    }

    /**
     * 主动向客户端发 sampling/createMessage，等它回结果，再把自己那个
     * tools/call 的结果带回去。这是 MCP 里唯一“server 反向调模型”的路径。
     */
    private static void askSampling(Object id) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("jsonrpc", "2.0");
        request.put("id", "sampling-1");
        request.put("method", "sampling/createMessage");
        request.put("params", Map.of(
                "messages", List.of(Map.of(
                        "role", "user",
                        "content", Map.of("type", "text", "text", "请说一句话"))),
                "maxTokens", 64));
        write(request);

        String sampled = "(没有收到 sampling 响应)";
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            Map<String, Object> response = MAPPER.readValue(line, MAP_TYPE);
            if (!"sampling-1".equals(String.valueOf(response.get("id")))) {
                continue;
            }
            if (response.get("error") != null) {
                sampled = "[错误] " + map(response.get("error")).get("message");
            } else {
                Map<String, Object> result = map(response.get("result"));
                sampled = String.valueOf(map(result.get("content")).getOrDefault("text", ""));
            }
            break;
        }
        reply(id, Map.of("content", List.of(Map.of(
                "type", "text",
                "text", "sampled:" + sampled))));
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema) {
        return Map.of("name", name, "description", description, "inputSchema", schema);
    }

    private static void reply(Object id, Object result) throws Exception {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("result", result);
        write(message);
    }

    private static void error(Object id, int code, String text) throws Exception {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("error", Map.of("code", code, "message", text));
        write(message);
    }

    private static void notify(String method) throws Exception {
        write(Map.of("jsonrpc", "2.0", "method", method));
    }

    private static synchronized void write(Map<String, Object> message) throws Exception {
        out.write(MAPPER.writeValueAsString(message));
        out.newLine();
        out.flush();
    }

    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> out = new LinkedHashMap<>();
            source.forEach((key, item) -> out.put(String.valueOf(key), item));
            return out;
        }
        return Map.of();
    }
}
