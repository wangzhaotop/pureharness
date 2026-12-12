package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;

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

    /**
     * 上一次摘要调用的用量。
     * <p>
     * 压缩本身也要花钱——把这段算进去，agent 的 token 账才是完整的。
     * 只记最后一次，不累加：调用方每次压缩后加一次，累加会导致重复计账。
     */
    private Usage lastUsage = Usage.ZERO;

    /** 上一次摘要调用花了多少。没压过就是 ZERO。 */
    public Usage lastUsage() {
        return lastUsage;
    }

    private final ChatModel model;
    /** 运行时可调。Web 端的“自动压缩”下拉改的就是它。 */
    private volatile int maxTokens;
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

    /** 调整压缩阈值（token 数）。已经在跑的会话下一轮就会按新值判断。 */
    public Compactor setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens <= 0 ? 32000 : maxTokens;
        return this;
    }

    /** 当前压缩阈值。 */
    public int maxTokens() {
        return maxTokens;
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
     * <p>
     * <b>失败会抛 {@link CompactionException}，调用方必须保持原历史不动。</b>
     * 不要"降级成一句失败说明"——那等于把消息丢了还假装成功。
     *
     * @return 压缩后的历史；如果没什么可压的，返回原样
     * @throws CompactionException 摘要调用失败（429、超时、返回空等）
     */
    public List<Message> compact(List<Message> history) {
        if (history == null || history.size() <= keepRecent + 1) {
            return new ArrayList<>(history == null ? List.of() : history);
        }

        // ===== 1. 找安全切点 =====
        int cut = safeCut(history);

        // ===== 2. 分离三段：system / 中间段（要压的）/ 保留段 =====
        int from = firstMiddleIndex(history);
        Message system = from == 1 ? history.get(0) : null;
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

    /**
     * 硬截断。不走模型，直接把中间段丢掉，在 system 里留一条说明。
     * <p>
     * <b>为什么需要它</b>：摘要调用一直失败（比如持续 429）时，如果什么都不做，
     * 历史会一直涨，下一轮直接撞上 {@code context length exceeded}——到那一步连压缩都发不出去了，
     * 整个会话彻底不能用。宁可丢掉中间段（模型会忘记中间发生了什么），也要保住会话还能继续。
     * <p>
     * 和 {@link #compact} 共用 {@link #safeCut}：切点同样不能落在 tool 消息上。
     * <p>
     * 不联网、不抛异常、不改动传入的 list。
     *
     * @return 截断后的新历史；中间段为空时返回原样
     */
    public List<Message> truncate(List<Message> history) {
        if (history == null || history.isEmpty()) {
            return new ArrayList<>();
        }

        int cut = safeCut(history);
        int from = firstMiddleIndex(history);
        if (cut <= from) {
            return new ArrayList<>(history);   // 中间段是空的，没东西可丢
        }

        Message system = from == 1 ? history.get(0) : null;
        List<Message> keep = history.subList(cut, history.size());

        List<Message> result = new ArrayList<>(keep.size() + 1);
        result.add(mergeTruncationIntoSystem(system, cut - from));
        result.addAll(keep);
        return result;
    }

    /**
     * 算安全切点：{@code cut} 之前（不含）是要压/要丢的中间段，{@code cut} 起是保留段。
     * <p>
     * 关键：切点不能落在 tool 消息上。tool 前面必须有对应的 assistant(tool_calls)，
     * 否则发出去就是 400：messages with role 'tool' must be a response to
     * a preceding message with 'tool_calls'。
     * <p>
     * compact 和 truncate 共用这一份——两处各写一遍，迟早有一处忘了回退，
     * 而忘了回退的后果是整段历史再也发不出去。
     */
    private int safeCut(List<Message> history) {
        int cut = history.size() - keepRecent;
        while (cut > 0 && Message.TOOL.equals(history.get(cut).role())) {
            cut--;
        }
        return cut;
    }

    /** 中间段的起点：第 0 条是 system 时，中间段从第 1 条开始。 */
    private static int firstMiddleIndex(List<Message> history) {
        return Message.SYSTEM.equals(history.get(0).role()) ? 1 : 0;
    }

    /** 摘要拼进 system，而不是新开一条消息——避免出现连续同角色的消息。 */
    private static Message mergeIntoSystem(Message system, String summary) {
        String base = system == null ? "" : system.content();
        String merged = (base.isBlank() ? "" : base.strip() + "\n\n")
                + "---\n【更早对话的摘要】\n"
                + summary;
        return Message.system(merged);
    }

    /** 截断说明拼进 system。丢掉的东西必须留个痕迹，否则模型会以为对话就是从半截开始的。 */
    private static Message mergeTruncationIntoSystem(Message system, int dropped) {
        String note = "【更早的对话已因超出上下文被丢弃】共丢弃 " + dropped + " 条消息";
        String base = system == null ? "" : system.content();
        String merged = base.isBlank() ? note : base.strip() + "\n\n---\n" + note;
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
            lastUsage = response.usage();   // 压缩的钱也是钱
        } catch (RuntimeException e) {
            // 429 / 超时 / 网络错误——不要降级，直接抛出去让调用方放弃这次压缩
            throw new CompactionException("摘要调用失败：" + e.getMessage(), e);
        }

        String content = response.content();
        if (content == null || content.isBlank()) {
            throw new CompactionException("摘要调用返回空内容");
        }
        return content.strip();
    }

    /**
     * 压缩失败。
     * <p>
     * 单独一个异常类型，是为了让调用方能区分"压缩失败"和"其他异常"——
     * 前者应该保持原历史、下轮再试；后者该往上抛。
     */
    public static final class CompactionException extends RuntimeException {

        public CompactionException(String message) {
            super(message);
        }

        public CompactionException(String message, Throwable cause) {
            super(message, cause);
        }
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
