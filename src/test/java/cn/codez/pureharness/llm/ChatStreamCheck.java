package cn.codez.pureharness.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 第四步验收：流式。本地假服务端一条一条推，看客户端能不能边收边给、能不能把碎片拼回来。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-09
 */
public final class ChatStreamCheck {

    private static int passed;
    private static int failed;

    private ChatStreamCheck() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("ChatStreamCheck —— 流式（SSE）自检");
        System.out.println();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // ---------- 端点 1：纯文本流 ----------
        server.createContext("/stream/text", exchange -> stream(exchange, List.of(
                choice("{\"role\":\"assistant\",\"content\":\"\"}"),
                choice("{\"content\":\"能\"}"),
                choice("{\"content\":\"穿\"}"),
                choice("{\"content\":\"，26 度。\"}"),
                "{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}",
                "{\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":8,\"total_tokens\":28}}",
                "[DONE]"
        )));

        // ---------- 端点 2：工具调用流（arguments 分三片） ----------
        server.createContext("/stream/tool", exchange -> stream(exchange, List.of(
                choice("{\"role\":\"assistant\",\"content\":\"\"}"),
                choice("{\"tool_calls\":[{\"index\":0,\"id\":\"call_abc\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"get_weather\",\"arguments\":\"\"}}]}"),
                choice("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"city\\\"\"}}]}"),
                choice("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\":\\\"北京\\\"}\"}}]}"),
                "{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                "[DONE]"
        )));

        // ---------- 端点 3：推理通道 ----------
        server.createContext("/stream/reasoning", exchange -> stream(exchange, List.of(
                choice("{\"reasoning_content\":\"先查\"}"),
                choice("{\"reasoning_content\":\"一下天气\"}"),
                choice("{\"content\":\"26 度\"}"),
                "{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}",
                "[DONE]"
        )));

        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        System.out.println("假服务端：" + base);
        System.out.println();

        List<Message> messages = List.of(Message.user("北京今天能穿短袖吗？"));

        try {
            // ---------- ① 纯文本流 ----------
            System.out.println("① 纯文本流");
            OpenAiChatModel model = new OpenAiChatModel(base, "sk-test", "fake", "/stream/text");

            List<Long> stamps = new ArrayList<>();
            StringBuilder received = new StringBuilder();
            ChatResponse response = model.chatStream(messages, List.of(), delta -> {
                stamps.add(System.currentTimeMillis());
                received.append(delta);
                System.out.println("   +" + (stamps.size()) + "  [" + delta + "]");
            });

            System.out.println();
            check("增量拼起来 = 完整内容", "能穿，26 度。".equals(received.toString()));
            check("返回值也是完整内容", "能穿，26 度。".equals(response.content()));
            check("finishReason = stop", "stop".equals(response.finishReason()));
            check("usage 从收尾块拿到", response.usage().totalTokens() == 28);
            check("是边收边给，不是最后一次性给",
                    stamps.size() == 3
                            && stamps.get(stamps.size() - 1) - stamps.get(0) >= 30);

            // ---------- ② 工具调用流 ----------
            System.out.println();
            System.out.println("② 工具调用流（arguments 分三片）");
            OpenAiChatModel toolModel = new OpenAiChatModel(base, "sk-test", "fake", "/stream/tool");
            ChatResponse toolResponse = toolModel.chatStream(messages, List.of(), delta -> { });

            check("聚合出一个 tool_call", toolResponse.toolCalls().size() == 1);
            ToolCall call = toolResponse.toolCalls().get(0);
            System.out.println("   " + call);
            check("id 拼对", "call_abc".equals(call.id()));
            check("name 拼对", "get_weather".equals(call.name()));
            check("arguments 分片拼对", "{\"city\":\"北京\"}".equals(call.arguments()));
            check("finishReason = tool_calls", "tool_calls".equals(toolResponse.finishReason()));

            // ---------- ③ 推理通道 ----------
            System.out.println();
            System.out.println("③ 推理通道（reasoning_content 与 content 分流）");
            OpenAiChatModel reasoningModel =
                    new OpenAiChatModel(base, "sk-test", "fake", "/stream/reasoning");
            StringBuilder thinking = new StringBuilder();
            StringBuilder body = new StringBuilder();
            reasoningModel.chatStream(messages, List.of(), body::append, thinking::append);

            System.out.println("   reasoning = " + thinking);
            System.out.println("   content   = " + body);
            check("思考走独立通道", "先查一下天气".equals(thinking.toString()));
            check("正文没被思考污染", "26 度".equals(body.toString()));
        } finally {
            server.stop(0);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 把 delta 包进完整的 choices 结构里。 */
    private static String choice(String deltaJson) {
        return "{\"choices\":[{\"index\":0,\"delta\":" + deltaJson + "}]}";
    }

    /** 一条一条推，每条之间停 20ms，模拟模型逐字吐。 */
    private static void stream(HttpExchange exchange, List<String> payloads) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);   // 0 = 长度未知，走 chunked
        try (OutputStream out = exchange.getResponseBody()) {
            for (String payload : payloads) {
                out.write(("data: " + payload + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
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
