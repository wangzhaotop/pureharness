package cn.codez.pureharness.llm;

import java.util.List;
import java.util.Map;

/**
 * 一次 chat/completions 调用的结果。
 * <p>
 * 报文形状：
 * {
 * "model": "deepseek-chat",
 * "choices": [{
 * "index": 0,
 * "message": {"role":"assistant","content":"能，26 度。"},
 * "finish_reason": "stop"
 * }],
 * "usage": {"prompt_tokens":182,"completion_tokens":24,"total_tokens":206}
 * }
 * <p>
 * finish_reason 的四种取值：
 * stop           正常说完
 * tool_calls     模型要调工具，AgentLoop 继续循环
 * length         被 max_tokens 截断，回复不完整
 * content_filter 被安全策略拦了
 *
 * @author Wangzzz
 * @version 1.0
 * @data 2026/12/8 23:03
 */
public record ChatResponse(Message message, Usage usage, String finishReason) {

    public String content() {
        return message.content();
    }

    public List<ToolCall> toolCalls() {
        return message.toolCalls();
    }

    /** 模型是否要求调工具。AgentLoop 靠这个决定是继续循环还是收尾。 */
    public boolean wantsTools(){
        return message.hasToolCalls();
    }

    /** 被 max_tokens 截断了——回复不完整，得告诉用户或者调大上限。 */
    public boolean truncated() {
        return "length".equals(finishReason);
    }

    public static ChatResponse fromWire(Map<String , Object> root){
        if (root == null){
            throw new IllegalArgumentException("响应体是 null");
        }

        List<Object> choices = Wire.asList(root.get("choices"));
        if (choices == null || choices.isEmpty()) {
            throw new IllegalArgumentException("响应里没有 choices：" + root);
        }

        Map<String, Object> choice = Wire.asObj(choices.get(0));

        // message 的形状跟请求里的 assistant 消息完全一样，直接复用第一步的 fromWire。
        // 这是整个设计里最舒服的一点：模型回复 = 下一条历史消息。
        Message message = Message.fromWire(Wire.asObj(choice.get("message")));

        return new ChatResponse(
                message,
                Usage.fromWire(Wire.asObj(root.get("usage"))),
                Wire.str(choice, "finish_reason"));
    }
































}
