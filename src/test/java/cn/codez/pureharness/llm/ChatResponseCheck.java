package cn.codez.pureharness.llm;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

/**
 * 第二步验收：把两段真实形态的响应报文拆成 ChatResponse。
 *
 * <p>重点看 ③：模型回复的 message 直接就能拼进历史，不需要任何转换。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-08
 */
public final class ChatResponseCheck {

    private ChatResponseCheck() {
    }

    /** 真实形态的响应：模型决定调工具。 */
    private static final String TOOL_CALL_WIRE = """
            {
              "id": "chatcmpl-abc",
              "model": "deepseek-chat",
              "choices": [{
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "",
                  "tool_calls": [{
                    "id": "call_abc123",
                    "type": "function",
                    "function": {"name": "get_weather", "arguments": "{\\"city\\":\\"北京\\"}"}
                  }]
                },
                "finish_reason": "tool_calls"
              }],
              "usage": {"prompt_tokens": 182, "completion_tokens": 24, "total_tokens": 206}
            }
            """;

    /** 普通文本回复，没有 tool_calls，也没有 usage（部分网关不给）。 */
    private static final String TEXT_WIRE = """
            {
              "choices": [{
                "index": 0,
                "message": {"role": "assistant", "content": "能，26 度。"},
                "finish_reason": "stop"
              }]
            }
            """;

    /** 网关出错时的形态：choices 是空数组。直接 get(0) 会崩，得走兜底分支。 */
    private static final String EMPTY_CHOICES_WIRE = """
            {"choices": [], "error": {"message": "quota exceeded"}}
            """;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        System.out.println("ChatResponseCheck —— 响应解析自检");
        System.out.println();

        // ---------- ① 工具调用 ----------
        System.out.println("① 工具调用响应");
        ChatResponse response = ChatResponse.fromWire(read(TOOL_CALL_WIRE));
        System.out.println("   finishReason = " + response.finishReason());
        System.out.println("   content      = [" + response.content() + "]");
        System.out.println("   wantsTools   = " + response.wantsTools());
        System.out.println("   truncated    = " + response.truncated());
        System.out.println("   toolCalls    = " + response.toolCalls());
        System.out.println("   usage        = " + response.usage());

        // ---------- ② 纯文本，没有 usage ----------
        System.out.println();
        System.out.println("② 纯文本响应（没有 usage 字段）");
        ChatResponse text = ChatResponse.fromWire(read(TEXT_WIRE));
        System.out.println("   finishReason = " + text.finishReason());
        System.out.println("   content      = " + text.content());
        System.out.println("   wantsTools   = " + text.wantsTools());
        System.out.println("   usage        = " + text.usage());

        // ---------- ③ 回复就是下一条历史消息 ----------
        System.out.println();
        System.out.println("③ 回复能直接接进历史（本步骤的核心）");
        System.out.println("   " + response.message().toWire());

        // ---------- ④ 空 choices 必须报错而不是崩 ----------
        System.out.println();
        System.out.println("④ choices 为空时给出可读的异常");
        try {
            ChatResponse.fromWire(read(EMPTY_CHOICES_WIRE));
            System.out.println("   ✗ 应该抛异常，但没有");
            System.exit(1);
        } catch (IllegalArgumentException e) {
            System.out.println("   ✓ " + e.getMessage());
        }

        System.out.println();
        System.out.println("全部通过");
    }

    private static Map<String, Object> read(String wire) throws Exception {
        return MAPPER.readValue(wire, new TypeReference<Map<String, Object>>() { });
    }
}
