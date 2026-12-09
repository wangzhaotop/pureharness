package cn.codez.pureharness.llm;

import java.util.List;
import java.util.Map;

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
}
