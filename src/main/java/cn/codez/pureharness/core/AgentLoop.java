package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 整个项目的心脏。
 * <p>
 * Anthropic 在《Building effective agents》里说得很直白：
 * "表现最好的 Agent 实现，没有一个用复杂框架。它们都是 LLM 在循环里根据环境反馈调用工具。"
 * <p>
 * 这个类就是那句话的代码。把它压缩一下，只有三行：
 * <pre>
 * 调模型 → 模型要工具就执行 → 结果塞回历史 → 再调模型
 * </pre>
 * 剩下的全是边界处理：最多转几轮、工具报错怎么办、过程中怎么观察。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class AgentLoop {

    private final ChatModel model;
    private final ToolRegistry tools;
    private final List<Message> history = new ArrayList<>();
    private final int maxRounds;
    private final Consumer<String> onDelta;
    private final LoopListener listener;

    /**
     * 实验开关：只在第一轮带工具，后续轮次不带。
     * <p>
     * 默认 false（每轮都带）。打开后第 2 轮起请求体里没有 {@code tools} 字段。
     * 用途是让你亲眼看到"不带工具"会发生什么——真模型下大概率直接 400，
     * 或者模型从此不再调工具，只会纯聊天。
     */
    private boolean toolsOnlyFirstRound;

    public AgentLoop(ChatModel model, ToolRegistry tools) {
        this(model, tools, 8);
    }

    /** 只指定最大轮次，不关心流式输出和观察钩子。 */
    public AgentLoop(ChatModel model, ToolRegistry tools, int maxRounds) {
        this(model, tools, maxRounds, delta -> { }, LoopListener.NOOP);
    }

    public AgentLoop(ChatModel model, ToolRegistry tools, int maxRounds,
                     Consumer<String> onDelta, LoopListener listener) {
        this.model = model;
        this.tools = tools;
        this.maxRounds = maxRounds <= 0 ? 8 : maxRounds;
        this.onDelta = onDelta == null ? delta -> { } : onDelta;
        this.listener = listener == null ? LoopListener.NOOP : listener;
    }

    /** 打开"只在第一轮带工具"的实验开关。 */
    public AgentLoop toolsOnlyFirstRound(boolean on) {
        this.toolsOnlyFirstRound = on;
        return this;
    }

    /** 设 system 提示。必须在第一次 run 之前调。 */
    public AgentLoop system(String prompt) {
        history.add(Message.system(prompt));
        return this;
    }

    /** 完整历史。想持久化会话就把它存下来。 */
    public List<Message> history() {
        return history;
    }

    /**
     * 跑一轮对话：从用户这句话开始，一直转到模型不再要工具为止。
     *
     * @return 模型的最终回答（内容同时也通过 onDelta 流式输出过了）
     */
    public String run(String userInput) {
        history.add(Message.user(userInput));

        for (int round = 1; round <= maxRounds; round++) {
            listener.onRound(round, history.size());

            // ===== 1. 调模型 =====
            // 默认每轮都传 tools.schemas()——工具清单是请求的一部分，不是会话状态。
            // 打开 toolsOnlyFirstRound 后，第 2 轮起传空列表，用来验证"不带工具会怎样"。
            boolean withTools = !toolsOnlyFirstRound || round == 1;
            ChatResponse response = model.chatStream(
                    history, withTools ? tools.schemas() : List.of(), onDelta);

            // ===== 2. 模型的回复就是下一条历史消息 =====
            // 这一行是整个 Agent 的支点。想通它，后面全顺。
            history.add(response.message());

            // ===== 3. 不调工具 = 说完了，收工 =====
            if (!response.wantsTools()) {
                return response.content();
            }

            // ===== 4. 要调工具：逐个执行，逐个回填 =====
            // 一条 assistant 消息可能带多个 tool_calls（并行调用），
            // 那就要回多条 tool 消息，id 一一对应。
            for (ToolCall call : response.toolCalls()) {
                listener.onToolCall(call);
                String result = tools.execute(call.name(), call.arguments());
                listener.onToolResult(call, result);
                history.add(Message.tool(call.id(), result));
            }

            // 循环回到第 1 步：带着工具结果再问一次模型
        }

        // 转满还没停：要么模型钻牛角尖，要么工具一直返回错误让它反复试
        return "（已达最大轮次 " + maxRounds + "，任务没完成。可能是模型卡在某个工具上了）";
    }
}
