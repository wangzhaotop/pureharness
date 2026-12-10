package cn.codez.pureharness.llm;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Mock / 重试 / 配置 三件的验收。
 * <p>
 * 重试部分不用假服务端，直接用"会炸的假模型"——因为要测的是重试逻辑，
 * 不是 HTTP。这样能精确控制"第几次成功""抛什么错"。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class MockRetryCheck {

    private static int passed;
    private static int failed;

    private MockRetryCheck() {
    }

    public static void main(String[] args) {
        System.out.println("MockRetryCheck —— Mock / 重试 / 配置");
        System.out.println();

        // ========== ① Mock 按剧本走 ==========
        System.out.println("① MockChatModel 按剧本顺序回复");
        MockChatModel mock = new MockChatModel()
                .thenToolCall("call_1", "get_weather", "{\"city\":\"北京\"}")
                .thenReply("北京 26 度，晴天。");

        List<Message> messages = List.of(Message.user("北京今天能穿短袖吗？"));

        ChatResponse first = mock.chat(messages);
        ChatResponse second = mock.chat(messages);

        System.out.println("   第 1 次：" + first.finishReason() + " " + first.toolCalls());
        System.out.println("   第 2 次：" + second.content());
        check("第 1 次要调工具", first.wantsTools());
        check("工具名对", first.toolCalls().get(0).name().equals("get_weather"));
        check("第 2 次是文本", "北京 26 度，晴天。".equals(second.content()));
        check("剧本用完了", mock.remaining() == 0);

        // ========== ② Mock 的流式 ==========
        System.out.println();
        System.out.println("② Mock 的流式逐字输出");
        MockChatModel streamMock = new MockChatModel().thenReply("能穿");
        StringBuilder collected = new StringBuilder();
        streamMock.chatStream(messages, List.of(), collected::append);
        System.out.println("   收到：" + collected);
        check("按字符拆开", "能穿".equals(collected.toString()));

        // ========== ③ Mock 兜底 ==========
        System.out.println();
        System.out.println("③ 剧本用完后的兜底");
        ChatResponse fallback = new MockChatModel().chat(messages);
        System.out.println("   " + fallback.content());
        check("回显用户的话", fallback.content().contains("北京今天能穿短袖吗"));

        // ========== ④ 重试：5xx 重试后成功 ==========
        System.out.println();
        System.out.println("④ 500 重试两次后成功");
        FlakyModel flaky = new FlakyModel(3, 500);
        ChatModel retrying = new RetryingChatModel(flaky, 3, 10);
        ChatResponse recovered = retrying.chat(messages, List.of());
        System.out.println("   调用次数 = " + flaky.calls + "，结果 = " + recovered.content());
        check("第 3 次成功", "ok".equals(recovered.content()));
        check("总共调了 3 次", flaky.calls == 3);

        // ========== ⑤ 重试：401 不重试 ==========
        System.out.println();
        System.out.println("⑤ 401 不重试");
        FlakyModel unauthorized = new FlakyModel(999, 401);
        ChatModel noRetry = new RetryingChatModel(unauthorized, 3, 10);
        try {
            noRetry.chat(messages, List.of());
            check("401 应该抛异常", false);
        } catch (LlmException e) {
            check("只调了 1 次", unauthorized.calls == 1);
            check("状态码 401", e.statusCode() == 401);
        }

        // ========== ⑥ 重试：流式吐过字就不重试 ==========
        System.out.println();
        System.out.println("⑥ 流式已经吐字后不再重试");
        EmittingThenFailingModel emitter = new EmittingThenFailingModel();
        ChatModel retryingStream = new RetryingChatModel(emitter, 3, 10);
        StringBuilder shown = new StringBuilder();
        try {
            retryingStream.chatStream(messages, List.of(), shown::append);
            check("应该抛异常", false);
        } catch (LlmException e) {
            System.out.println("   已显示内容：" + shown);
            check("只调了 1 次（没有重试）", emitter.calls == 1);
            check("内容没被重复输出", "已吐出的内容".equals(shown.toString()));
        }

        // ========== ⑦ 配置层 ==========
        System.out.println();
        System.out.println("⑦ 配置层");
        System.out.println("   " + ModelConfig.describe());
        check("create() 不为 null", ModelConfig.create() != null);
        if (!ModelConfig.isConfigured()) {
            check("没配 key 时自动退回 Mock", ModelConfig.create() instanceof MockChatModel);
        } else {
            System.out.println("   （已配置真实 key，跳过 Mock 兜底断言）");
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 前 failTimes 次抛指定状态码，之后成功。 */
    private static final class FlakyModel implements ChatModel {

        private final int failTimes;
        private final int statusCode;
        private int calls;

        FlakyModel(int failTimes, int statusCode) {
            this.failTimes = failTimes;
            this.statusCode = statusCode;
        }

        @Override
        public String modelName() {
            return "flaky";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            calls++;
            if (calls < failTimes) {
                throw new LlmException(statusCode, "boom");
            }
            return new ChatResponse(Message.assistant("ok"), Usage.ZERO, "stop");
        }
    }

    /** 吐一个字再炸——用来验证"已经输出过就不能重试"。 */
    private static final class EmittingThenFailingModel implements ChatModel {

        private int calls;

        @Override
        public String modelName() {
            return "emitter";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ChatResponse chatStream(List<Message> messages, List<Map<String, Object>> tools,
                                       Consumer<String> onDelta, Consumer<String> onReasoningDelta) {
            calls++;
            onDelta.accept("已吐出的内容");
            throw new LlmException(500, "流中途断了");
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
