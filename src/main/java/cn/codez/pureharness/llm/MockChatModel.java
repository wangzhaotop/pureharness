package cn.codez.pureharness.llm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 不联网的假模型。没有 API Key 也能把整条链路跑起来。
 * <p>
 * 用法是"排队剧本"——你预先排好每一步要回什么，它按顺序吐：
 * <pre>
 * ChatModel mock = new MockChatModel()
 *         .thenToolCall("call_1", "get_weather", "{\"city\":\"北京\"}")
 *         .thenReply("北京 26 度，晴天。");
 * </pre>
 * 这样 AgentLoop 那种"调工具 → 回填 → 再调"的多轮逻辑，不用花一分钱就能测。
 * <p>
 * 剧本用完之后的兜底是"回显你说的话"，方便随手试。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class MockChatModel implements ChatModel {

    /** 从问句里抠出算式，例如 "365*24*3600"。 */
    private static final Pattern EXPRESSION = Pattern.compile("[0-9][0-9+\\-*/().\\s]{4,}");

    private final String name;
    private final Deque<ChatResponse> script = new ArrayDeque<>();

    public MockChatModel() {
        this("mock");
    }

    public MockChatModel(String name) {
        this.name = name == null ? "mock" : name;
    }

    /** 排一条纯文本回复。 */
    public MockChatModel thenReply(String content) {
        script.add(new ChatResponse(Message.assistant(content), Usage.ZERO, "stop"));
        return this;
    }

    /** 排一条"要调工具"的回复。 */
    public MockChatModel thenToolCall(String id, String toolName, String argumentsJson) {
        Message message = new Message(Message.ASSISTANT, "",
                List.of(new ToolCall(id, toolName, argumentsJson)), null);
        script.add(new ChatResponse(message, Usage.ZERO, "tool_calls"));
        return this;
    }

    /** 排一条"一次要调多个工具"的回复（并行调用）。 */
    public MockChatModel thenToolCalls(ToolCall... calls) {
        Message message = new Message(Message.ASSISTANT, "", List.of(calls), null);
        script.add(new ChatResponse(message, Usage.ZERO, "tool_calls"));
        return this;
    }

    /** 还剩几条剧本。 */
    public int remaining() {
        return script.size();
    }

    @Override
    public String modelName() {
        return name;
    }

    @Override
    public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
        ChatResponse scripted = script.poll();
        if (scripted != null) {
            return scripted;
        }

        // 剧本用完了，按规则"演"一下——协议是真的，智能是演的
        Message last = messages.isEmpty() ? null : messages.get(messages.size() - 1);
        if (last != null && Message.TOOL.equals(last.role())) {
            // 刚收到工具结果 → 收尾
            return new ChatResponse(Message.assistant(summarize(messages)), Usage.ZERO, "stop");
        }
        return decide(lastUser(messages));
    }

    /** 简单规则：问时间就调 get_time，看到算式就调 calculator，都不像就回声。 */
    private ChatResponse decide(String question) {
        List<ToolCall> calls = new ArrayList<>();

        if (question.contains("几点") || question.contains("时间") || question.contains("日期")
                || question.contains("星期") || question.contains("几号")) {
            calls.add(new ToolCall("mock_time", "get_time", "{}"));
        }

        Matcher matcher = EXPRESSION.matcher(question);
        if (matcher.find()) {
            String expression = matcher.group().strip();
            if (expression.matches(".*[+\\-*/].*")) {
                calls.add(new ToolCall("mock_calc", "calculator",
                        "{\"expression\":\"" + expression + "\"}"));
            }
        }

        if (!calls.isEmpty()) {
            return new ChatResponse(new Message(Message.ASSISTANT, "", calls, null),
                    Usage.ZERO, "tool_calls");
        }
        return new ChatResponse(Message.assistant("（mock）你说的是：" + question), Usage.ZERO, "stop");
    }

    /** 把最后一串 tool 结果拼成一句话。 */
    private static String summarize(List<Message> messages) {
        List<String> results = new ArrayList<>();
        for (int i = messages.size() - 1; i >= 0 && Message.TOOL.equals(messages.get(i).role()); i--) {
            results.add(0, messages.get(i).content());
        }
        return "（mock）" + String.join("；", results);
    }

    /**
     * 流式：把整段回复按字符拆开，一个个回调，模拟真实的逐字输出。
     * <p>
     * 真实模型是按 token 拆的，这里按 char 拆只是演示效果——反正最终拼出来的字符串一样。
     */
    @Override
    public ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                   Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
        ChatResponse response = chat(messages, tools);
        String content = response.content();
        for (int i = 0; i < content.length(); i++) {
            onDelta.accept(String.valueOf(content.charAt(i)));
        }
        return response;
    }

    private static String lastUser(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message message = messages.get(i);
            if (Message.USER.equals(message.role())) {
                return message.content();
            }
        }
        return "";
    }
}
