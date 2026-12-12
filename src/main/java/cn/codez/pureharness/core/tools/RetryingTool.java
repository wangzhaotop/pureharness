package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 工具级重试装饰器。包在任意 {@link Tool} 外面，被装饰的工具一行不用改。
 * <pre>
 * Tool webFetch = new RetryingTool(new WebFetchTool());
 * </pre>
 * <p>
 * 和 {@code RetryingChatModel} 的分工很清楚：模型 API 的重试归模型层管，
 * 工具这一层只管工具自己的暂时性故障。两层各重试各的，不互相打掩护——
 * 否则一次网络抖动会被放大成 {@code 3 × 3 = 9} 次请求。
 * <p>
 * <b>为什么只给只读网络工具套</b>：重试的前提是"再试一次和第一次等价"。
 * 读网页满足；写文件、跑命令不满足——第一次可能已经写成功了，只是响应没回来，
 * 重试就是写两遍、跑两遍。所以：
 * <ul>
 *   <li>{@code fs_write} / {@code fs_edit} / {@code run_command} 一律不包</li>
 *   <li>本类还有一道兜底：{@link Risk#HIGH} 的工具直接跳过重试，只跑一次</li>
 * </ul>
 * <p>
 * <b>哪些错误值得重试</b>：
 * <ul>
 *   <li>{@link IOException}（含 {@link HttpTimeoutException}、{@link SocketTimeoutException}、
 *       {@link ConnectException}）——连不上、超时、连接被重置，对端临时问题</li>
 *   <li>消息里明确写了 {@code HTTP 429}（限流）或 {@code HTTP 5xx}（服务端故障）</li>
 * </ul>
 * <b>哪些不该重试</b>：400/401/403/404 这些普通 4xx、URL 少了参数、内容类型不支持之类的
 * 参数错误——重试一百次结果一样，只是把用户的等待拉长三倍。{@link InterruptedException}
 * 也不重试：用户点了取消，你还在 300ms、600ms 地敲对端，纯属添乱。
 * <p>
 * <b>为什么要告诉模型"/我重试过"</b>：重试是罕见事件，悄悄发生会让人误判网络质量。
 * 成功时在结果前面加一行 {@code （web_fetch 第 2 次尝试成功）}，模型和用户都能看见
 * "这次多花了一次往返"。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class RetryingTool implements Tool {

    /** 默认最多尝试 3 次（含第一次）。 */
    private static final int DEFAULT_MAX_ATTEMPTS = 3;

    /** 默认首次退避 300ms，之后 600ms——对端在喘气，别把它按死。 */
    private static final long DEFAULT_INITIAL_BACKOFF_MILLIS = 300;

    /**
     * 从错误消息里认出"暂时性状态码"。
     * <p>
     * 工具是用 {@link IllegalArgumentException} 报 HTTP 错误的（{@code "HTTP 500：..."}），
     * 光看异常类型分不出 404 和 500，所以只能看消息。要求写成带 {@code HTTP } 前缀的
     * 完整形式，免得正文里随便一个 "500" 就被当成服务端故障。
     */
    private static final Pattern TRANSIENT_STATUS = Pattern.compile("HTTP\\s+(?:429|5\\d{2})(?!\\d)");

    private final Tool delegate;
    private final int maxAttempts;
    private final long initialBackoffMillis;

    /** 默认 3 次尝试、初始退避 300ms。 */
    public RetryingTool(Tool delegate) {
        this(delegate, DEFAULT_MAX_ATTEMPTS, DEFAULT_INITIAL_BACKOFF_MILLIS);
    }

    /**
     * @param maxAttempts          总尝试次数（含第一次），小于 1 按 1 处理
     * @param initialBackoffMillis 第一次退避时长，之后每次翻倍
     */
    public RetryingTool(Tool delegate, int maxAttempts, long initialBackoffMillis) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate 不能为空");
        }
        this.delegate = delegate;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.initialBackoffMillis = Math.max(0, initialBackoffMillis);
    }

    // ============================================================
    // 元信息：全部原样委托
    // ============================================================
    // 装饰器不能改变被装饰者对模型的样子。名字变了，模型就找不到工具；
    // description 变了，模型就不知道该怎么调；风险等级变了，审批就形同虚设。

    @Override
    public String name() {
        return delegate.name();
    }

    @Override
    public String description() {
        return delegate.description();
    }

    @Override
    public Map<String, Object> parameters() {
        return delegate.parameters();
    }

    /**
     * 风险等级必须原样透传：{@code web_fetch} 的 {@link Risk#MEDIUM} 决定了"确认模式"下
     * 要不要问用户。包一层就悄悄降级成 LOW，等于把这道闸拆了。
     */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return delegate.risk(arguments);
    }

    // ============================================================
    // 执行
    // ============================================================

    /**
     * 执行，失败按需重试。
     * <p>
     * 最终失败时<b>抛出最后一次异常</b>，不在这里拼错误字符串——{@link ToolRegistry#execute}
     * 统一加工成 {@code "错误：..."} 回填给模型。装饰器自己再包一层文案，
     * 错误格式就不一致了，模型看到的提示也会变味。
     */
    @Override
    public String execute(Map<String, Object> arguments) throws Exception {
        // 写操作只跑一次：重试的语义是"再试一次和第一次等价"，写不满足这个前提
        int attempts = delegate.risk(arguments) == Risk.HIGH ? 1 : maxAttempts;

        for (int attempt = 1; ; attempt++) {
            try {
                String result = delegate.execute(arguments);
                return attempt == 1 ? result : notice(attempt, result);
            } catch (Exception e) {
                if (attempt >= attempts || !retryable(e)) {
                    throw e;
                }
                sleep(backoffMillis(attempt));
            }
        }
    }

    /** 重试成功后在正文前加一行，说明这次多花了几次往返。 */
    private String notice(int attempt, String result) {
        String line = "（" + delegate.name() + " 第 " + attempt + " 次尝试成功）";
        return result == null ? line : line + "\n" + result;
    }

    /**
     * 这个异常值不值得再试一次。
     * <p>
     * 先看中断——{@code WebFetchTool} 会把 {@link InterruptedException} 包成
     * {@code IllegalStateException("抓取被中断")}，包的壳里还藏着原因。
     * 中断优先于一切：哪怕它同时是个 {@link IOException}，也必须停。
     */
    private static boolean retryable(Throwable error) {
        if (interrupted(error) || Thread.currentThread().isInterrupted()) {
            return false;
        }
        for (Throwable t = error; t != null; t = t.getCause()) {
            // HttpTimeoutException 覆盖"等响应头超时"和 HttpConnectTimeoutException（连接超时）；
            // SocketTimeoutException / ConnectException 覆盖更底层的读超时与连不上。
            // 三者都是 IOException 的子类，这里不逐个列，是因为 IOException 是它们的共同语义：
            // "网络这次没成功"，而不是"你参数写错了"。
            if (t instanceof IOException) {
                return true;
            }
        }
        return transientStatus(error);
    }

    /** 异常链里有没有"被中断"。 */
    private static boolean interrupted(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    /** 消息里明确写了 HTTP 429 / HTTP 5xx 才算暂时性。普通 4xx 让它原样失败。 */
    private static boolean transientStatus(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && TRANSIENT_STATUS.matcher(message).find()) {
                return true;
            }
        }
        return false;
    }

    /** 指数退避：300ms、600ms、1200ms…（按 {@code initialBackoffMillis} 缩放）。 */
    private long backoffMillis(int attempt) {
        int shift = Math.min(Math.max(attempt - 1, 0), 20);   // 防移位溢出，20 次退避早就该放弃了
        return initialBackoffMillis * (1L << shift);
    }

    /**
     * 等待。被中断就恢复中断位并立刻放弃——继续退避只会让取消变得更难。
     */
    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("重试等待被中断", e);
        }
    }
}