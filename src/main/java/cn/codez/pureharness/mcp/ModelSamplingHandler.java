package cn.codez.pureharness.mcp;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 用宿主当前的 {@link ChatModel} 响应 MCP sampling 请求。
 * <p>
 * 把 MCP 的 messages 转成 pureharness 的 {@link Message}，不带任何工具，
 * 跑一次纯文本补全。模型选择、温度、maxTokens 这些偏好暂时忽略——
 * 宿主只有一个模型，按自己的配置来。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class ModelSamplingHandler implements McpSamplingHandler {

    private final ChatModel model;

    public ModelSamplingHandler(ChatModel model) {
        if (model == null) {
            throw new IllegalArgumentException("model 不能为空");
        }
        this.model = model;
    }

    @Override
    public String createMessage(String serverName, Map<String, Object> params) throws Exception {
        List<Message> messages = new ArrayList<>();

        String systemPrompt = str(params.get("systemPrompt"));
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(Message.system(systemPrompt));
        }

        Object raw = params.get("messages");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> message = map(item);
                String role = str(message.get("role"));
                String content = content(message.get("content"));
                if (content == null || content.isBlank()) {
                    continue;
                }
                if (Message.ASSISTANT.equals(role)) {
                    messages.add(Message.assistant(content));
                } else {
                    messages.add(Message.user(content));
                }
            }
        }
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("sampling 请求没有可用消息");
        }
        return model.chat(messages, List.of()).content();
    }

    /** MCP content 可能是字符串，也可能是 {type,text} 或 content 数组。 */
    private static String content(Object value) {
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Map<?, ?> map) {
            return str(map.get("text"));
        }
        if (value instanceof List<?> list) {
            StringBuilder out = new StringBuilder();
            for (Object item : list) {
                if (item instanceof Map<?, ?> part) {
                    String text = str(part.get("text"));
                    if (text != null) {
                        if (out.length() > 0) {
                            out.append('\n');
                        }
                        out.append(text);
                    }
                }
            }
            return out.toString();
        }
        return null;
    }

    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            source.forEach((key, item) -> out.put(String.valueOf(key), item));
            return out;
        }
        return Map.of();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
