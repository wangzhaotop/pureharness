package cn.codez.pureharness.llm;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 重试装饰器。包在任意 {@link ChatModel} 外面，不改它一行代码。
 * <p>
 * 这是装饰器模式最典型的用法：能力靠"套一层"加上去，而不是塞进被装饰的类里。
 * <pre>
 * ChatModel model = new RetryingChatModel(new OpenAiChatModel(...));
 * </pre>
 * <p>
 * <b>哪些错误值得重试</b>：
 * <ul>
 *   <li>网络层失败（{@code statusCode < 0}）——连不上、超时、连接被重置</li>
 *   <li>429 限流——等一会儿就好</li>
 *   <li>5xx 服务端故障——对端临时问题</li>
 * </ul>
 * <b>哪些不该重试</b>：400 报文错了、401 key 错了、403 没权限、404 路径错了——
 * 重试一百次结果一样，只是浪费时间。
 * <p>
 * <b>流式的特殊约束</b>：一旦已经吐出去过字，就不能重试了。
 * 用户屏幕上已经有"北京今天"，你重试会再从头说一遍，变成"北京今天北京今天"。
 * 所以流式只在"一个字都还没发"的时候重试。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class RetryingChatModel implements ChatModel {

    private final ChatModel delegate;
    private final int maxAttempts;
    private final long initialBackoffMillis;

    public RetryingChatModel(ChatModel delegate) {
        this(delegate, 3, 500);
    }

    public RetryingChatModel(ChatModel delegate, int maxAttempts, long initialBackoffMillis) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate 不能为空");
        }
        this.delegate = delegate;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.initialBackoffMillis = Math.max(0, initialBackoffMillis);
    }

    @Override
    public String modelName() {
        return delegate.modelName();
    }

    @Override
    public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
        for (int attempt = 1; ; attempt++) {
            try {
                return delegate.chat(messages, tools);
            } catch (LlmException e) {
                if (!retryable(e) || attempt >= maxAttempts) {
                    throw e;
                }
                Trace.retry(attempt, e);
                sleep(backoffMillis(attempt));
            }
        }
    }

    @Override
    public ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                   Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
        // 记一下有没有吐过字。用数组是因为 lambda 里要写外部变量。
        boolean[] emitted = {false};

        Consumer<String> guardedText = delta -> {
            emitted[0] = true;
            onDelta.accept(delta);
        };
        Consumer<String> guardedReasoning = delta -> {
            emitted[0] = true;
            onReasoningDelta.accept(delta);
        };

        for (int attempt = 1; ; attempt++) {
            try {
                return delegate.chatStream(messages, tools, guardedText, guardedReasoning);
            } catch (LlmException e) {
                // 已经吐过字了就不能重试，否则用户会看到重复内容
                if (emitted[0] || !retryable(e) || attempt >= maxAttempts) {
                    throw e;
                }
                Trace.retry(attempt, e);
                sleep(backoffMillis(attempt));
            }
        }
    }

    /** 网络失败 / 429 / 5xx 才值得重试。 */
    private static boolean retryable(LlmException e) {
        return e.isNetworkError()
                || e.statusCode() == 429
                || e.statusCode() >= 500;
    }

    /** 指数退避：500ms、1s、2s、4s… */
    private long backoffMillis(int attempt) {
        return initialBackoffMillis * (1L << (attempt - 1));
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(-1, null, "重试等待被中断", e);
        }
    }
}
