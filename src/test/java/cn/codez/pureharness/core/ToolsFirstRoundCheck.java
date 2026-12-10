package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.CalculatorTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 对比实验：每轮带工具 vs 只在第一轮带工具。
 * <p>
 * 用一个会记账的假模型，把每轮实际收到的工具数量记下来。
 * 跑完就能看到 {@code AgentLoop} 到底往每轮请求里塞了几个工具。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class ToolsFirstRoundCheck {

    private ToolsFirstRoundCheck() {
    }

    public static void main(String[] args) {
        ToolRegistry tools = new ToolRegistry()
                .register(new GetTimeTool())
                .register(new CalculatorTool());

        System.out.println("ToolsFirstRoundCheck —— 每轮到底带了几个工具");
        System.out.println();

        // ---------- 默认：每轮都带 ----------
        RecordingModel normal = new RecordingModel();
        String answerA = new AgentLoop(normal, tools).run("现在几点了？");

        System.out.println("① 默认（每轮都带）");
        System.out.println("   每轮工具数：" + normal.toolCounts);
        System.out.println("   回答：" + answerA);
        System.out.println();

        // ---------- 实验：只在第一轮带 ----------
        RecordingModel experimental = new RecordingModel();
        String answerB = new AgentLoop(experimental, tools)
                .toolsOnlyFirstRound(true)
                .run("现在几点了？");

        System.out.println("② 开关打开（只在第一轮带）");
        System.out.println("   每轮工具数：" + experimental.toolCounts);
        System.out.println("   回答：" + answerB);
        System.out.println();

        // ---------- 对比 ----------
        System.out.println("③ 对比");
        System.out.println("   默认      第 1 轮 " + normal.toolCounts.get(0)
                + " 个工具，第 2 轮 " + normal.toolCounts.get(1) + " 个工具");
        System.out.println("   实验      第 1 轮 " + experimental.toolCounts.get(0)
                + " 个工具，第 2 轮 " + experimental.toolCounts.get(1) + " 个工具");
        System.out.println();

        System.out.println("注意：这个假模型不校验协议，所以两边的回答都是\"好了\"。");
        System.out.println("但真实的 OpenAI 兼容接口在第 2 轮收到 tool 消息却没有 tools 字段时，");
        System.out.println("会返回 400：messages with role 'tool' must be a response to a preceding message with 'tool_calls'，");
        System.out.println("或者直接忽略工具能力，模型从此只会纯聊天。");
        System.out.println();

        boolean ok = normal.toolCounts.equals(List.of(2, 2))
                && experimental.toolCounts.equals(List.of(2, 0));
        System.out.println(ok ? "✓ 行为符合预期：默认 2/2，实验 2/0" : "✗ 行为不符合预期");

        // ---------- ④ 工具定义的字节稳定性（缓存的前提） ----------
        System.out.println();
        System.out.println("④ 工具定义的字节稳定性");
        String first = serialize(tools.schemas());
        String second = serialize(tools.schemas());
        System.out.println("   第 1 次序列化 " + first.length() + " 字符");
        System.out.println("   第 2 次序列化 " + second.length() + " 字符");
        ok &= check("两次序列化字节完全一致", first.equals(second));
        ok &= check("返回同一个实例，没有重建", tools.schemas() == tools.schemas());

        // 追加工具，前面的前缀必须原样不动
        ToolRegistry growing = new ToolRegistry().register(new GetTimeTool());
        String before = serialize(growing.schemas());
        growing.register(new CalculatorTool());
        String after = serialize(growing.schemas());
        String prefix = before.substring(0, before.length() - 1);   // 去掉结尾的 ]
        System.out.println("   追加工具前 " + before.length() + " 字符，追加后 " + after.length() + " 字符");
        ok &= check("追加工具后，原前缀一个字节都没变", after.startsWith(prefix));

        if (!ok) {
            System.exit(1);
        }
    }

    private static String serialize(List<Map<String, Object>> schemas) {
        try {
            return new ObjectMapper().writeValueAsString(schemas);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean check(String label, boolean condition) {
        System.out.println((condition ? "  ✓ " : "  ✗ ") + label);
        return condition;
    }

    /** 会记账的假模型：第一轮要工具，第二轮给答案，同时记下每轮收到的工具数。 */
    private static final class RecordingModel implements ChatModel {

        private final List<Integer> toolCounts = new ArrayList<>();
        private int calls;

        @Override
        public String modelName() {
            return "recording";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            throw new UnsupportedOperationException("这个假模型只走流式");
        }

        @Override
        public ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                       Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
            toolCounts.add(tools == null ? 0 : tools.size());
            calls++;

            if (calls == 1) {
                Message message = new Message(Message.ASSISTANT, "",
                        List.of(new ToolCall("call_1", "get_time", "{}")), null);
                return new ChatResponse(message, Usage.ZERO, "tool_calls");
            }

            Message message = Message.assistant("好了");
            onDelta.accept("好了");
            return new ChatResponse(message, Usage.ZERO, "stop");
        }
    }
}
