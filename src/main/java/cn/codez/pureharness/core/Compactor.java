package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;

import java.util.ArrayList;
import java.util.List;

/**
 * 上下文压缩。历史太长时，把中间一段交给模型总结，只保留 system + 摘要 + 最近几条原文。
 * <pre>
 * 压缩前：[system][user1][asst1][tool1][user2][asst2][tool2][user3][asst3]
 *                       ↓
 * 压缩后：[system + 摘要][user3][asst3]
 * </pre>
 * <p>
 * <b>它只动 messages，不碰 tools。</b>工具清单是每次请求的独立字段，跟历史无关。
 * <p>
 * <b>代价</b>：压缩会改写历史前缀，服务端的 prompt cache 从改写点开始全部失效。
 * 所以阈值要设高（窗口的 70-75%），攒久一点压一次，而不是频繁小压。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class Compactor {

    /** 摘要指令。重点在"不要保留什么"——大部分 token 是工具结果，读完就没用了。 */
    private static final String SUMMARY_PROMPT = """
            把下面这段对话压缩成 300 字以内的要点，供后续对话参考。保留：
            1. 用户的目标和约束
            2. 已经确认的事实（具体数字、文件路径、代码结论）
            3. 还没解决的问题

            不要保留：工具调用的过程细节、失败的尝试、重复的内容、客套话。

            只输出摘要正文，不要加"好的"之类的开场白。
            """;

    /** 摘要输入里，单条工具结果最多留多少字符。压缩的输入本身也要压。 */
    private static final int MAX_TOOL_CHARS_IN_TRANSCRIPT = 400;

    /** 摘要输入里，单条普通消息最多留多少字符。 */
    private static final int MAX_MESSAGE_CHARS_IN_TRANSCRIPT = 800;

    /** 摘要输入的总长度上限，防止"为了压缩反而先炸一次"。 */
    private static final int MAX_TRANSCRIPT_CHARS = 24000;

    private final ChatModel model;
    private final int maxTokens;
    private final int keepRecent;

    public Compactor(ChatModel model) {
        this(model, 32000, 6);
    }

    /**
     * @param model      用来做摘要的模型（通常就是主模型）
     * @param maxTokens  超过这个估算值就触发压缩
     * @param keepRecent 保留最近几条原文
     */
    public Compactor(ChatModel model, int maxTokens, int keepRecent) {
        if (model == null) {
            throw new IllegalArgumentException("model 不能为空");
        }
        this.model = model;
        // 非法值才回落默认，不要偷偷把用户设的阈值抬高
        this.maxTokens = maxTokens <= 0 ? 32000 : maxTokens;
        this.keepRecent = Math.max(2, keepRecent);
    }

    /**
     * 该不该压？
     * <p>
     * 除了"超阈值"，还有一个防抖条件：<b>保留段本身不能就快把阈值占满了</b>。
     * <p>
     * 否则会出现抖动：压完还是超阈值 → 下一轮又压 → 每轮都破一次缓存，
     * 比不压还贵。阈值设得太低时最容易撞上。
     */
    public boolean shouldCompact(List<Message> history) {
        if (history == null || history.size() <= keepRecent + 2) {
            return false;   // 太短了，压完也没什么可留的
        }
        if (TokenEstimator.estimate(history) <= maxTokens) {
            return false;
        }
        int tailTokens = TokenEstimator.estimate(
                history.subList(history.size() - keepRecent, history.size()));
        return tailTokens < maxTokens * 0.7;
    }

    /** 估一下当前历史多少 token。 */
    public int estimateTokens(List<Message> history) {
        return TokenEstimator.estimate(history);
    }

    /**
     * 压缩。返回一份新历史，不改动传入的 list。
     *
     * @return 压缩后的历史；如果没什么可压的，返回原样
     */
    public List<Message> compact(List<Message> history) {
        if (history == null || history.size() <= keepRecent + 1) {
            return new ArrayList<>(history == null ? List.of() : history);
        }

        // ===== 1. 找安全切点 =====
        // 关键：切点不能落在 tool 消息上。tool 前面必须有对应的 assistant(tool_calls)，
        // 否则发出去就是 400：messages with role 'tool' must be a response to
        // a preceding message with 'tool_calls'
        int cut = history.size() - keepRecent;
        while (cut > 0 && Message.TOOL.equals(history.get(cut).role())) {
            cut--;
        }

        // ===== 2. 分离三段：system / 中间段（要压的）/ 保留段 =====
        Message system = Message.SYSTEM.equals(history.get(0).role()) ? history.get(0) : null;
        int from = system != null ? 1 : 0;
        if (cut <= from) {
            return new ArrayList<>(history);   // 中间段是空的
        }

        List<Message> middle = history.subList(from, cut);
        List<Message> keep = history.subList(cut, history.size());

        // ===== 3. 让模型总结中间段 =====
        String summary = summarize(middle);

        // ===== 4. 组装：system（拼上摘要）+ 保留段 =====
        List<Message> result = new ArrayList<>(keep.size() + 1);
        result.add(mergeIntoSystem(system, summary));
        result.addAll(keep);
        return result;
    }

    /** 摘要拼进 system，而不是新开一条消息——避免出现连续同角色的消息。 */
    private static Message mergeIntoSystem(Message system, String summary) {
        String base = system == null ? "" : system.content();
        String merged = (base.isBlank() ? "" : base.strip() + "\n\n")
                + "---\n【更早对话的摘要】\n"
                + summary;
        return Message.system(merged);
    }

    private String summarize(List<Message> middle) {
        String transcript = render(middle);
        List<Message> request = List.of(
                Message.system("你是对话压缩器，负责把长对话压成简短要点。"),
                Message.user(SUMMARY_PROMPT + "\n---\n" + transcript));

        ChatResponse response;
        try {
            response = model.chat(request);
        } catch (RuntimeException e) {
            // 摘要失败不该让整个对话崩掉。退化成一句说明，至少结构是合法的。
            return "（更早的对话已因超出上下文被丢弃，摘要生成失败：" + e.getMessage() + "）";
        }

        String content = response.content();
        if (content == null || content.isBlank()) {
            return "（更早的对话已因超出上下文被丢弃，摘要为空）";
        }
        return content.strip();
    }

    /**
     * 把要压的消息渲染成纯文本。
     * <p>
     * 这里刻意截断：工具结果动辄几千字，原样塞进摘要请求，等于"为了省 token 先花一次大 token"。
     */
    private static String render(List<Message> messages) {
        StringBuilder sb = new StringBuilder();
        for (Message message : messages) {
            if (sb.length() > MAX_TRANSCRIPT_CHARS) {
                sb.append("…（后面还有 ").append(messages.size()).append(" 条，已省略）\n");
                break;
            }
            if (Message.TOOL.equals(message.role())) {
                sb.append("[工具结果] ")
                        .append(truncate(message.content(), MAX_TOOL_CHARS_IN_TRANSCRIPT))
                        .append('\n');
            } else if (message.hasToolCalls()) {
                sb.append("[请求工具] ");
                for (ToolCall call : message.toolCalls()) {
                    sb.append(call.name()).append('(').append(call.arguments()).append(") ");
                }
                sb.append('\n');
            } else {
                sb.append('[').append(message.role()).append("] ")
                        .append(truncate(message.content(), MAX_MESSAGE_CHARS_IN_TRANSCRIPT))
                        .append('\n');
            }
        }
        return sb.toString();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replace("\n", " ⏎ ");
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }
}
