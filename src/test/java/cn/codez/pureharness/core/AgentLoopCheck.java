package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.MockChatModel;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;

import java.util.List;
import java.util.Map;

/**
 * AgentLoop 验收：用 Mock 剧本模拟"模型要工具 → 执行 → 回填 → 再问"的全过程。
 * <p>
 * 重点不是"最后答案对不对"，而是<b>历史里到底多了几条消息、顺序对不对</b>——
 * 那才是 Agent 真正在做的事。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class AgentLoopCheck {

    private static int passed;
    private static int failed;

    private AgentLoopCheck() {
    }

    public static void main(String[] args) {
        ToolRegistry tools = new ToolRegistry()
                .register(new GetTimeTool())
                .register(new CalculatorTool());

        // ========== ① 一次工具调用：4 条历史 ==========
        System.out.println("① 一次工具调用");
        MockChatModel mock = new MockChatModel()
                .thenToolCall("call_1", "get_time", "{}")
                .thenReply("现在是 2026-12-10 晚上。");

        AgentLoop agent = new AgentLoop(mock, tools);
        String answer = agent.run("现在几点了？");

        List<Message> history = agent.history();
        for (int i = 0; i < history.size(); i++) {
            Message m = history.get(i);
            System.out.println("   [" + i + "] " + m.role()
                    + (m.hasToolCalls() ? " tool_calls=" + m.toolCalls() : "")
                    + (Message.TOOL.equals(m.role()) ? " id=" + m.toolCallId() : ""));
        }

        check("最终回答正确", "现在是 2026-12-10 晚上。".equals(answer));
        check("历史 4 条", history.size() == 4);
        check("[0] 是 user", Message.USER.equals(history.get(0).role()));
        check("[1] 是 assistant 带 tool_calls",
                Message.ASSISTANT.equals(history.get(1).role()) && history.get(1).hasToolCalls());
        check("[2] 是 tool", Message.TOOL.equals(history.get(2).role()));
        check("[2] 的 toolCallId 对得上", "call_1".equals(history.get(2).toolCallId()));
        // 不要断言具体年份——那会让这个自检在跨年后自己变红。
        // 只验"结果像时间"：包含四位年份 + 至少一个冒号。
        String timeResult = history.get(2).content();
        check("[2] 的结果是真实时间", timeResult.matches(".*\\d{4}-\\d{2}-\\d{2}.*:.*"));
        check("[3] 是 assistant 文本",
                Message.ASSISTANT.equals(history.get(3).role()) && !history.get(3).hasToolCalls());

        // ========== ② 并行工具调用：5 条历史 ==========
        System.out.println();
        System.out.println("② 一条回复要调两个工具");
        MockChatModel parallel = new MockChatModel()
                .thenToolCalls(
                        new ToolCall("c1", "get_time", "{}"),
                        new ToolCall("c2", "calculator", "{\"expression\":\"365*24*3600\"}"))
                .thenReply("时间拿到了，一年有 31536000 秒。");

        AgentLoop parallelAgent = new AgentLoop(parallel, tools);
        parallelAgent.run("现在几点？一年多少秒？");
        List<Message> h2 = parallelAgent.history();

        for (int i = 0; i < h2.size(); i++) {
            Message m = h2.get(i);
            System.out.println("   [" + i + "] " + m.role()
                    + (Message.TOOL.equals(m.role()) ? " id=" + m.toolCallId() + " → " + m.content() : ""));
        }

        check("历史 5 条", h2.size() == 5);
        check("两条 tool 消息", Message.TOOL.equals(h2.get(2).role()) && Message.TOOL.equals(h2.get(3).role()));
        check("id 顺序对应 c1", "c1".equals(h2.get(2).toolCallId()));
        check("id 顺序对应 c2", "c2".equals(h2.get(3).toolCallId()));
        check("计算器算对了", "31536000".equals(h2.get(3).content()));

        // ========== ③ 工具不存在：错误当成反馈回填 ==========
        System.out.println();
        System.out.println("③ 调一个不存在的工具");
        MockChatModel wrongTool = new MockChatModel()
                .thenToolCall("cx", "no_such_tool", "{}")
                .thenReply("抱歉，我搞错了。");

        AgentLoop wrongAgent = new AgentLoop(wrongTool, tools);
        String wrongAnswer = wrongAgent.run("帮我查一下");
        String feedback = wrongAgent.history().get(2).content();

        System.out.println("   回填给模型的错误：" + feedback);
        check("错误信息回填进历史", feedback.contains("不存在名为 no_such_tool"));
        check("循环没被打断，模型还能继续", "抱歉，我搞错了。".equals(wrongAnswer));

        // ========== ④ 参数非法：也不抛异常 ==========
        System.out.println();
        System.out.println("④ 参数不是合法 JSON");
        MockChatModel badArgs = new MockChatModel()
                .thenToolCall("cy", "calculator", "{不是json}")
                .thenReply("我再试试。");
        AgentLoop badArgsAgent = new AgentLoop(badArgs, tools);
        badArgsAgent.run("算一下");
        String badFeedback = badArgsAgent.history().get(2).content();
        System.out.println("   回填给模型的错误：" + badFeedback);
        check("参数错误被兜住", badFeedback.contains("参数不是合法 JSON"));

        // ========== ⑤ 死循环保护 ==========
        System.out.println();
        System.out.println("⑤ 模型一直要工具，靠 maxRounds 兜底");
        MockChatModel looping = new MockChatModel();
        for (int i = 0; i < 10; i++) {
            looping.thenToolCall("loop_" + i, "get_time", "{}");
        }
        AgentLoop limited = new AgentLoop(looping, tools, 3);
        String limitedAnswer = limited.run("一直查时间");
        System.out.println("   " + limitedAnswer);
        check("达到上限后停下", limitedAnswer.contains("最大轮次"));
        check("历史条数受控（1 user + 3×(assistant+tool) = 7）", limited.history().size() == 7);

        // ========== ⑥ 真实用量累加 ==========
        System.out.println();
        System.out.println("⑥ 多轮调用的 usage 累加");
        ChatModel metered = new ChatModel() {
            private int calls;

            @Override
            public String modelName() {
                return "metered";
            }

            @Override
            public ChatResponse chat(List<Message> messages,
                                     List<Map<String, Object>> toolList) {
                calls++;
                // 每轮固定 100 输入 / 10 输出，方便验证加法
                cn.codez.pureharness.llm.Usage usage =
                        new cn.codez.pureharness.llm.Usage(100, 10, 110);
                if (calls == 1) {
                    Message message = new Message(Message.ASSISTANT, "",
                            List.of(new ToolCall("u1", "get_time", "{}")), null);
                    return new ChatResponse(message, usage, "tool_calls");
                }
                return new ChatResponse(Message.assistant("好了"), usage, "stop");
            }
        };

        AgentLoop meteredAgent = new AgentLoop(metered, tools);
        meteredAgent.run("现在几点");
        cn.codez.pureharness.llm.Usage total = meteredAgent.lastUsage();
        System.out.println("   两轮累计：" + total);
        check("promptTokens = 200（两轮各 100）", total.promptTokens() == 200);
        check("completionTokens = 20", total.completionTokens() == 20);
        check("totalTokens = 220", total.totalTokens() == 220);
        check("isPresent() 为 true", total.isPresent());

        // Mock 模式没有 usage，应该是 ZERO 且 isPresent() false
        AgentLoop mockAgent = new AgentLoop(new MockChatModel().thenReply("ok"), tools);
        mockAgent.run("你好");
        check("Mock 模式 lastUsage 是 ZERO", !mockAgent.lastUsage().isPresent());

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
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
