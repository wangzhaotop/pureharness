package cn.codez.pureharness.llm;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 配置层。把 baseUrl / apiKey / model 从代码里挪出去。
 * <p>
 * 读取优先级（前面的赢）：
 * <ol>
 *   <li>JVM 参数：{@code -Dpureharness.api-key=sk-xxx}</li>
 *   <li>环境变量：{@code PUREHARNESS_API_KEY}</li>
 *   <li>工作目录下的 {@code application.properties}</li>
 *   <li>代码里的默认值</li>
 * </ol>
 * <p>
 * 为什么是这个顺序：命令行参数最临时（一次运行），环境变量次之（一次终端会话），
 * 配置文件最持久。越临时的优先级越高，符合直觉。
 * <p>
 * {@link #create()} 在没有 apiKey 时返回 {@link MockChatModel}——
 * 这样项目克隆下来不配任何东西就能跑。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class ModelConfig {

    /** DeepSeek 的 OpenAI 兼容地址，便宜好用，适合练手。 */
    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    public static final String DEFAULT_MODEL = "deepseek-chat";

    /** 查不到模型信息时的兜底窗口。 */
    public static final int DEFAULT_CONTEXT_WINDOW = 128000;

    private static final String PROPERTIES_FILE = "application.properties";

    /** 配置文件只读一次。 */
    private static Properties cached;

    private ModelConfig() {
    }

    public static String baseUrl() {
        return get("base-url", "PUREHARNESS_BASE_URL", DEFAULT_BASE_URL);
    }

    public static String apiKey() {
        return get("api-key", "PUREHARNESS_API_KEY", "");
    }

    public static String model() {
        return get("model", "PUREHARNESS_MODEL", DEFAULT_MODEL);
    }

    /**
     * 历史超过多少估算 token 就压缩。
     * <p>
     * 显式配置优先；没配时按模型窗口的 80% 计算，最少 32000。
     * 这样 128K 模型在 ~102K 压缩，1M 模型在 ~839K 才压缩——不会出现
     * “模型能装 1M，应用却在 32K 就把上下文洗了”的错位。
     */
    public static int compactThreshold() {
        String explicit = get("compact-threshold", "PUREHARNESS_COMPACT_THRESHOLD", null);
        if (!isBlank(explicit)) {
            try {
                return Integer.parseInt(explicit.strip());
            } catch (NumberFormatException ignored) {
                // 配置写坏了就按模型窗口推
            }
        }
        return Math.max(32000, (int) (contextWindow() * 0.8));
    }

    /** 压缩时保留最近几条原文。默认 6。 */
    public static int compactKeepRecent() {
        return integer("compact-keep", "PUREHARNESS_COMPACT_KEEP", 6);
    }

    /**
     * 模型上下文窗口容量，用于 /context 的占比和剩余空间。
     * <p>
     * 优先级：显式配置 {@code pureharness.context-window} → 网关 {@code /v1/models}
     * 返回的 {@code context_length} → 默认 128K。
     * <p>
     * 它和 {@link #compactThreshold()} 是两回事：窗口是模型能力，阈值是我们
     * 主动压缩的位置。窗口按模型自动查，阈值按窗口比例算。
     */
    public static int contextWindow() {
        String explicit = get("context-window", "PUREHARNESS_CONTEXT_WINDOW", null);
        if (!isBlank(explicit)) {
            try {
                int value = Integer.parseInt(explicit.strip());
                if (value > 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // 配置写坏了就继续自动探测
            }
        }
        // Mock / 未配置模式不发网络请求，直接回退默认值
        int detected = isConfigured()
                ? ModelCatalog.contextLength(baseUrl(), apiKey(), model())
                : 0;
        return detected > 0 ? detected : DEFAULT_CONTEXT_WINDOW;
    }

    /**
     * 配好了吗？
     * <p>
     * 两种情况算配好：
     * <ul>
     *   <li>有 apiKey —— 直连云端</li>
     *   <li>base-url 不是默认值 —— 指向本地网关（如 Magpie、Ollama），通常不需要 key</li>
     * </ul>
     */
    public static boolean isConfigured() {
        return !apiKey().isBlank() || !DEFAULT_BASE_URL.equals(baseUrl());
    }

    /**
     * 造一个能用的模型。
     * <p>
     * 没配 key → Mock（开箱即跑）；配了 key → 真实模型 + 自动重试。
     */
    public static ChatModel create() {
        if (!isConfigured()) {
            return new MockChatModel();
        }
        return new RetryingChatModel(new OpenAiChatModel(baseUrl(), apiKey(), model()));
    }

    /** 一行摘要，启动时打印用。 */
    public static String describe() {
        return isConfigured()
                ? model() + " @ " + baseUrl()
                : "Mock 模式（未配置 PUREHARNESS_API_KEY，也没指定 base-url）";
    }

    private static String get(String key, String envKey, String fallback) {
        String value = System.getProperty("pureharness." + key);
        if (isBlank(value)) {
            value = System.getenv(envKey);
        }
        if (isBlank(value)) {
            value = properties().getProperty("pureharness." + key);
        }
        return isBlank(value) ? fallback : value.strip();
    }

    private static Properties properties() {
        if (cached != null) {
            return cached;
        }
        Properties properties = new Properties();
        Path path = Path.of(PROPERTIES_FILE);
        if (Files.exists(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                properties.load(in);
            } catch (IOException ignored) {
                // 配置文件坏了不该让程序起不来，退回默认值
            }
        }
        cached = properties;
        return cached;
    }

    private static int integer(String key, String envKey, int fallback) {
        String raw = get(key, envKey, null);
        if (isBlank(raw)) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
