package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.ToolCall;

/**
 * 循环过程的观察钩子。想打日志、画进度、统计轮次，都在这儿挂。
 * <p>
 * 全部是 {@code default} 空实现，用不到的直接不写。
 * <p>
 * 为什么不直接在 AgentLoop 里 {@code System.out.println}：循环不该关心输出长什么样。
 * CLI 想要彩色、Web 想要 JSON、测试想要静默——同一份循环，不同的观察者。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public interface LoopListener {

    /** 什么都不做的默认实现。 */
    LoopListener NOOP = new LoopListener() {
    };

    /** 每轮开始。 */
    default void onRound(int round, int historySize) {
    }

    /** 模型要求调某个工具。 */
    default void onToolCall(ToolCall call) {
    }

    /** 工具执行完，拿到结果（可能是错误信息）。 */
    default void onToolResult(ToolCall call, String result) {
    }

    /** 历史被压缩了：从 before 条变成 after 条。 */
    default void onCompact(int before, int after) {
    }

    /** 压缩失败，历史保持原样。通常是摘要调用 429 / 超时。 */
    default void onCompactFailed(String reason) {
    }

    /**
     * 连续压缩失败太多次，放弃了摘要，直接把中间段丢掉：从 before 条变成 after 条。
     * <p>
     * 和 {@link #onCompact} 分开，是因为这是"降级"而不是"压缩成功"——
     * 中间那段对话是真的没了，用户该知道。
     */
    default void onTruncate(int before, int after) {
    }
}
