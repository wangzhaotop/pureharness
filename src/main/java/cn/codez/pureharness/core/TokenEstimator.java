package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;

import java.util.List;

/**
 * 粗估 token 数。不需要精确，只需要"什么时候该压缩"这个判断够准。
 * <p>
 * Java 里没有 tiktoken（OpenAI 那个 BPE 分词器是 Python/Rust 的），
 * 自己实现一套 BPE 表又太重。所以用字符数硬估：
 * <pre>
 * 中文 / 日文 / 韩文   1 字 ≈ 1 token
 * 英文 / 代码          4 字符 ≈ 1 token
 * 每条消息             +4 token（role、分隔符等格式开销）
 * 每个 tool_call      +6 token（结构开销）
 * </pre>
 * <p>
 * 经验上误差在 ±20% 以内。对"阈值 32K 还是 30K"这种判断完全够用——
 * 反正真正该留的余量本来就得留。
 * <p>
 * 如果想更准，可以接各家官方接口返回的 {@code usage.prompt_tokens} 做校准：
 * 第一次调用拿到真实值，算出和估算值的比例，之后乘上去。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class TokenEstimator {

    /** 每条消息的固定开销：role、消息分隔符等。 */
    private static final int MESSAGE_OVERHEAD = 4;

    /** 每个 tool_call 的固定开销。 */
    private static final int TOOL_CALL_OVERHEAD = 6;

    /** 非 ASCII 字符的起点。超过这个码点基本就是 CJK 了。 */
    private static final char ASCII_LIMIT = 0x2E7F;

    /** 英文/代码：平均几个字符一个 token。 */
    private static final double CHARS_PER_TOKEN = 4.0;

    private TokenEstimator() {
    }

    /** 估一段文本。 */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += text.charAt(i) > ASCII_LIMIT ? 1.0 : 1.0 / CHARS_PER_TOKEN;
        }
        return (int) Math.ceil(tokens);
    }

    /** 估一条消息，含 tool_calls。 */
    public static int estimate(Message message) {
        if (message == null) {
            return 0;
        }
        int tokens = MESSAGE_OVERHEAD;
        tokens += estimate(message.role());
        tokens += estimate(message.content());
        tokens += estimate(message.toolCallId());
        for (ToolCall call : message.toolCalls()) {
            tokens += TOOL_CALL_OVERHEAD;
            tokens += estimate(call.id());
            tokens += estimate(call.name());
            tokens += estimate(call.arguments());
        }
        return tokens;
    }

    /** 估整段历史。 */
    public static int estimate(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int tokens = 0;
        for (Message message : messages) {
            tokens += estimate(message);
        }
        return tokens;
    }
}
