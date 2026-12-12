package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;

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

    /** 推理模型的思考通道。推理模型会先吐几十秒思考，再吐正文。 */
    private Consumer<String> onReasoning = delta -> { };

    /** 上下文压缩器。为 null 表示不压缩（历史会一直涨到窗口上限）。 */
    private Compactor compactor;

    /**
     * 上一次 run 的真实 token 用量（所有轮次 + 压缩调用之和）。
     * <p>
     * 为什么不用估算：{@code TokenEstimator} 是字符数硬估，误差 ±20%。
     * 界面上要显示"这次花了多少"，就得用服务端返回的真值，否则跟账单对不上。
     */
    private Usage lastUsage = Usage.ZERO;

    /**
     * 连续压缩失败次数。
     * <p>
     * 为什么要数：压缩失败（429 / 超时）时历史保持原样，下轮再试——这对偶发抖动是对的。
     * 但如果网关一直限流，历史就会一直涨到超过模型窗口，下一轮直接 {@code context length exceeded}，
     * 那时连压缩请求都发不出去，会话彻底废掉。所以要有个"认输"的出口。
     */
    private int compactFailures;

    /** 连续失败到这个次数就放弃摘要，改硬截断。3 次足够排除偶发抖动。 */
    private static final int MAX_COMPACT_FAILURES = 3;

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

    /**
     * 接住推理模型的思考增量。
     * <p>
     * 不接的话，思考阶段屏幕上什么都不出现——用户会以为卡死了。
     */
    public AgentLoop onReasoning(Consumer<String> consumer) {
        this.onReasoning = consumer == null ? delta -> { } : consumer;
        return this;
    }

    /** 挂上压缩器。不挂的话历史会一直涨，最终撞上窗口上限报错。 */
    public AgentLoop compactor(Compactor compactor) {
        this.compactor = compactor;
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
     * 上一次 {@link #run} 的真实用量。
     * <p>
     * 包含两部分的钱：每轮调模型的 usage，以及压缩时那次摘要调用的 usage。
     * Mock 模式或网关不回 usage 时是 {@link Usage#ZERO}——用 {@link Usage#isPresent()} 判断。
     */
    public Usage lastUsage() {
        return lastUsage;
    }

    /**
     * 跑一轮对话：从用户这句话开始，一直转到模型不再要工具为止。
     *
     * @return 模型的最终回答（内容同时也通过 onDelta 流式输出过了）
     */
    public String run(String userInput) {
        history.add(Message.user(userInput));

        // 本次 run 的累计用量。每轮都更新 lastUsage，这样中途 return 也能读到最新的
        Usage total = Usage.ZERO;
        lastUsage = Usage.ZERO;

        for (int round = 1; round <= maxRounds; round++) {
            listener.onRound(round, history.size());

            // ===== 0. 历史太长就先压 =====
            // 注意压缩只动 messages，tools 是另一个参数，不受影响
            if (compactor != null && compactor.shouldCompact(history)) {
                int before = history.size();
                try {
                    // 顺序很重要：先把结果算出来，成功了才动 history。
                    // 反过来（先 clear 再 compact）一旦压缩失败，历史就全没了。
                    List<Message> compacted = compactor.compact(history);
                    history.clear();
                    history.addAll(compacted);
                    compactFailures = 0;   // 通了就从零开始数
                    total = total.plus(compactor.lastUsage());   // 摘要调用的钱也算
                    lastUsage = total;
                    listener.onCompact(before, history.size());
                } catch (Compactor.CompactionException e) {
                    // 压缩失败（429 / 超时 / 摘要为空）：history 一个字都没动，下轮再试
                    compactFailures++;
                    listener.onCompactFailed(e.getMessage());

                    // 一直失败说明摘要这条路走不通了。再不动手，下一轮历史就会撞破模型窗口，
                    // 报 context length exceeded——那时连压缩都发不出去，会话就真废了。
                    // 所以这里认输：丢掉中间段，保住"还能继续聊"。
                    if (compactFailures >= MAX_COMPACT_FAILURES) {
                        int truncBefore = history.size();
                        List<Message> truncated = compactor.truncate(history);
                        history.clear();
                        history.addAll(truncated);
                        // 归零而不是保留：截断后历史已经降下来了，重新计数；
                        // 否则之后每轮都截一次，把保留段也一点点吃光。
                        compactFailures = 0;
                        listener.onTruncate(truncBefore, history.size());
                    }
                }
            }

            // ===== 1. 调模型 =====
            // 每轮都传 tools.schemas()——工具清单是请求的一部分，不是会话状态。
            ChatResponse response = model.chatStream(history, tools.schemas(), onDelta, onReasoning);

            // 记账：这一轮花了多少，累加进本次 run 的总量
            total = total.plus(response.usage());
            lastUsage = total;

            // ===== 2. 模型的回复就是下一条历史消息 =====
            // 这一行是整个 Agent 的支点。想通它，后面全顺。
            // 顺手把这一轮的用量挂上去——它不上协议，只给人看（界面/存盘）
            history.add(response.message().withUsage(response.usage()));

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
