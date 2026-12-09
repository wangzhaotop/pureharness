package cn.codez.pureharness.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 第三步验收：真的发一次 HTTP，但打到本地假服务端——不联网、不花钱。
 * <p>
 * 这个套路值得记住：先用假服务端把客户端搓对，再去接真模型。
 * 否则一旦 400，你分不清是自己报文拼错了还是 key 不对。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-09
 */
public final class ChatModelCheck {

    private static int passed;
    private static int failed;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    /** 假服务端固定返回这个。 */
    private static final String REPLY_WIRE = """
            {
              "id": "chatcmpl-local",
              "model": "fake-model",
              "choices": [{
                "index": 0,
                "message": {"role": "assistant", "content": "能穿，26 度。"},
                "finish_reason": "stop"
              }],
              "usage": {"prompt_tokens": 28, "completion_tokens": 7, "total_tokens": 35}
            }
            """;

    private ChatModelCheck() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("ChatModelCheck —— 第一次真的发 HTTP（本地假服务端）");
        System.out.println();

        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<String> capturedAuth = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            send(exchange, 200, REPLY_WIRE);
        });
        server.createContext("/unauthorized", exchange ->
                send(exchange, 401, "{\"error\":{\"message\":\"Invalid API key\"}}"));
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        System.out.println("假服务端：" + base);
        System.out.println();

        try {
            // ---------- ① 一次完整调用 ----------
            OpenAiChatModel model = new OpenAiChatModel(base, "sk-test-123", "fake-model");
            List<Message> messages = List.of(
                    Message.system("你是一个助手"),
                    Message.user("北京今天能穿短袖吗？"));

            ChatResponse response = model.chat(messages);

            System.out.println("① 模型回复");
            System.out.println("   content = " + response.content());
            System.out.println("   usage   = " + response.usage());
            check("解析出回复内容", "能穿，26 度。".equals(response.content()));
            check("promptTokens = 28", response.usage().promptTokens() == 28);
            check("totalTokens = 35", response.usage().totalTokens() == 35);
            check("finishReason = stop", "stop".equals(response.finishReason()));

            // ---------- ② 实际发出去的报文 ----------
            Map<String, Object> sent = MAPPER.readValue(capturedBody.get(), MAP_TYPE);
            System.out.println();
            System.out.println("② 实际发出去的请求体");
            System.out.println("   " + MAPPER.writeValueAsString(sent));
            System.out.println("   Authorization: " + capturedAuth.get());
            System.out.println();

            check("model 字段正确", "fake-model".equals(sent.get("model")));
            List<Object> sentMessages = Wire.asList(sent.get("messages"));
            check("带了两条消息", sentMessages != null && sentMessages.size() == 2);
            check("第一条是 system",
                    sentMessages != null
                            && "system".equals(Wire.str(Wire.asObj(sentMessages.get(0)), "role")));
            check("没有工具时不带 tools 字段", !sent.containsKey("tools"));
            check("Authorization 头正确", "Bearer sk-test-123".equals(capturedAuth.get()));

            // ---------- ③ 401 必须抛 LlmException ----------
            System.out.println();
            System.out.println("③ 401 错误路径");
            OpenAiChatModel bad = new OpenAiChatModel(base, "sk-wrong", "fake-model", "/unauthorized");
            try {
                bad.chat(messages);
                check("401 应该抛异常", false);
            } catch (LlmException e) {
                check("statusCode = 401", e.statusCode() == 401);
                check("异常消息带服务端原文", e.getMessage().contains("Invalid API key"));
                System.out.println("   " + e.getMessage());
            }
        } finally {
            server.stop(0);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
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
