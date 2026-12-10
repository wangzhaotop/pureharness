package cn.codez.pureharness.llm;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 报文观察开关。打开后，每次请求/响应都把原始 JSON 打到 stderr。
 * <p>
 * 这是整个项目最值钱的功能——SDK 出问题时，你需要的不是更聪明的代码，
 * 而是"到底发出去/收回来了什么"。
 * <p>
 * 默认关闭，因为报文很长，会淹没正常输出。用 {@link #enable(boolean)} 打开。
 * <p>
 * 注意打到 {@code System.err} 而不是 {@code System.out}：业务输出走 stdout，
 * 报文走 stderr，管道重定向时可以分开。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class Trace {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static volatile boolean enabled;

    private Trace() {
    }

    /** 打开/关闭。 */
    public static void enable(boolean on) {
        enabled = on;
    }

    public static boolean enabled() {
        return enabled;
    }

    /** 请求体。 */
    public static void request(String url, String body) {
        if (!enabled) {
            return;
        }
        System.err.println();
        System.err.println("→ POST " + url);
        System.err.println(pretty(body));
    }

    /** 非流式响应体。 */
    public static void response(String raw) {
        if (!enabled) {
            return;
        }
        System.err.println("← " + pretty(raw));
    }

    /** 流式的一个数据块。 */
    public static void chunk(String payload) {
        if (!enabled) {
            return;
        }
        System.err.println("← " + payload);
    }

    /**
     * 重试提示。这条不受开关控制——重试是罕见且重要的事，
     * 出问题时你会想知道"刚才悄悄试了几次"。
     */
    public static void retry(int attempt, Throwable error) {
        System.err.println("↻ 第 " + attempt + " 次调用失败，准备重试：" + error.getMessage());
    }

    /** 能格式化就格式化；不是 JSON（比如 {@code [DONE]}）就原样输出。 */
    private static String pretty(String raw) {
        if (raw == null || raw.isBlank()) {
            return "(empty)";
        }
        try {
            return MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(MAPPER.readTree(raw));
        } catch (Exception ignored) {
            return raw;
        }
    }
}
