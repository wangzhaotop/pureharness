package cn.codez.pureharness.llm;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 模型抽象。Harness 只认这个接口，不认 HTTP，也不认是哪家厂商。
 * <p>
 * 背后的实现可以是 OpenAI、DeepSeek、智谱、本地网关，甚至一个不联网的 Mock。
 * 上层（AgentLoop / 工具）一行都不用改——这就是"模型可插拔"的全部秘密。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-09
 */
public interface ChatModel {

    /** 模型标识，观测/日志用。 */
    String modelName();

    /** 纯文本对话，不带工具。 */
    default ChatResponse chat(List<Message> messages) {
        return chat(messages, List.of());
    }

    /**
     * 带工具清单的对话。
     *
     * @param tools 工具 Schema 列表，每项形如
     *              {"type":"function","function":{"name":..,"description":..,"parameters":{..}}}
     *              为空列表时请求体里不带 tools 字段
     */
    ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools);

    /** 流式对话：文本增量走 onDelta 回调，返回值是拼装完成的完整回复。 */
    default ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                    Consumer<String> onDelta) {
        return chatStream(messages, tools, onDelta, delta -> { });
    }

    /**
     * 流式对话（带推理通道）。
     * <p>
     * 推理模型（DeepSeek-R1 / GLM 思考模型 / Qwen3）的流式增量分两个阶段：
     * 先推 {@code delta.reasoning_content}（思考，可能几十秒），再推 {@code delta.content}（正文）。
     * <p>
     * 两个回调必须分开：混流会让"思考"污染正文；丢弃则用户在思考阶段看不到任何输出，
     * 部分网关甚至只发 reasoning_content，正文全程为空——表现为"空回复"。
     * <p>
     * 默认实现退化成非流式：整段回调一次。
     */
    default ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                    Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
        ChatResponse response = chat(messages, tools);
        if (!response.content().isEmpty()) {
            onDelta.accept(response.content());
        }
        return response;
    }
}
