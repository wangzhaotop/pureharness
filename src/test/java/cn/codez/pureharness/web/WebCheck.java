package cn.codez.pureharness.web;

import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.llm.MockChatModel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Web 适配层自检：不联网、不用真模型，验证 HTTP、SSE 和审批回传。
 *
 * <pre>
 * mvn -q test-compile
 * java -cp ... cn.codez.pureharness.web.WebCheck
 * </pre>
 */
public final class WebCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static int passed;
    private static int failed;

    private WebCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-web-check");
        MockChatModel model = new MockChatModel("mock-web")
                .thenToolCall("call_time", "get_time", "{}")
                .thenReply("时间已经查到了。")
                .thenToolCall("call_write", "fs_write", "{\"path\":\"web-check.txt\",\"content\":\"hello web\\n\"}")
                .thenReply("文件已经写好了。");

        WebServer server = new WebServer(0, model, new SessionStore(temp.resolve("sessions")), new Workspace(temp));
        server.start();
        try {
            testConfig(server);
            testMcpStatus(server);
            testCreateAndStream(server);
            testApproval(server, temp);
        } finally {
            server.stop();
            deleteRecursively(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testConfig(WebServer server) throws Exception {
        System.out.println("① 配置和静态页面");
        HttpResponse<String> config = get(server, "/api/config");
        check(config.statusCode() == 200, "GET /api/config 返回 200");
        check(config.body().contains("\"model\":\"mock-web\""), "配置返回模型名");
        HttpResponse<String> index = get(server, "/");
        check(index.statusCode() == 200 && index.body().contains("id=\"root\""), "GET / 返回前端入口");
    }

    private static void testMcpStatus(WebServer server) throws Exception {
        System.out.println("② MCP 状态接口");
        HttpResponse<String> response = get(server, "/api/mcp");
        check(response.statusCode() == 200, "GET /api/mcp 返回 200");
        JsonNode node = json(response);
        check(node.path("servers").isArray(), "返回 servers 数组");
        check(!node.path("configured").asBoolean(), "临时工作区没有 mcp.json");
    }

    private static void testCreateAndStream(WebServer server) throws Exception {
        System.out.println("③ 创建会话 + SSE 流式事件");
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();
        check(!sessionId.isBlank(), "POST /api/sessions 返回 id");
        check(session.path("messageCount").asInt() == 0, "新会话不把 system 计为消息");

        String body = postSse(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"现在几点了？\"}");
        check(body.contains("event: run.start"), "SSE 有 run.start");
        check(body.contains("event: round.start"), "SSE 有 round.start");
        check(body.contains("event: tool.call"), "SSE 有 tool.call");
        check(body.contains("event: tool.result"), "SSE 有 tool.result");
        check(body.contains("event: message.delta"), "SSE 有 message.delta");
        check(body.contains("event: run.end"), "SSE 有 run.end");
    }

    private static void testApproval(WebServer server, Path workspace) throws Exception {
        System.out.println("④ 审批闸门回传");
        JsonNode session = json(post(server, "/api/sessions", "{}"));
        String sessionId = session.path("id").asText();

        HttpResponse<java.io.InputStream> response = send(
                postRequest(server, "/api/sessions/" + sessionId + "/messages", "{\"content\":\"写一个文件\"}")
        );
        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        String event = "";
        String approvalId = null;
        String runId = null;
        StringBuilder transcript = new StringBuilder();
        while (true) {
            String line = reader.readLine();
            if (line == null) break;
            transcript.append(line).append('\n');
            if (line.startsWith("event:")) {
                event = line.substring(6).trim();
            } else if (line.startsWith("data:") && "approval.request".equals(event)) {
                JsonNode data = MAPPER.readTree(line.substring(5).trim());
                approvalId = data.path("approvalId").asText();
                runId = data.path("runId").asText();
                break;
            }
        }
        check(approvalId != null && !approvalId.isBlank(), "收到 approval.request");
        check(runId != null && !runId.isBlank(), "approval.request 带 runId");

        if (approvalId != null && runId != null) {
            HttpResponse<String> decision = post(server,
                    "/api/runs/" + runId + "/approvals/" + approvalId,
                    "{\"decision\":\"allow\"}");
            check(decision.statusCode() == 200, "POST 审批决定返回 200");
            String rest = reader.lines().reduce("", (a, b) -> a + b + "\n");
            transcript.append(rest);
            check(transcript.toString().contains("event: run.end"), "批准后 run 正常结束");
        }
        check(Files.exists(workspace.resolve("web-check.txt")), "批准后文件确实写入");
    }

    private static HttpResponse<String> get(WebServer server, String path) throws Exception {
        return CLIENT.send(
                HttpRequest.newBuilder(URI.create(base(server) + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
    }

    private static HttpResponse<String> post(WebServer server, String path, String body) throws Exception {
        return CLIENT.send(postRequest(server, path, body), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String postSse(WebServer server, String path, String body) throws Exception {
        return CLIENT.send(postRequest(server, path, body), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
    }

    private static HttpRequest postRequest(WebServer server, String path, String body) {
        return HttpRequest.newBuilder(URI.create(base(server) + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
    }

    private static HttpResponse<java.io.InputStream> send(HttpRequest request) throws Exception {
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    private static JsonNode json(HttpResponse<String> response) throws Exception {
        return MAPPER.readTree(response.body());
    }

    private static String base(WebServer server) {
        return "http://localhost:" + server.port();
    }

    private static void check(boolean condition, String message) {
        if (condition) {
            passed++;
            System.out.println("   ✓ " + message);
        } else {
            failed++;
            System.out.println("   ✗ " + message);
        }
    }

    private static void deleteRecursively(Path path) throws Exception {
        if (path == null || !Files.exists(path)) return;
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (Exception ignored) {
                    // 自检收尾失败不改变结论
                }
            });
        }
    }
}
