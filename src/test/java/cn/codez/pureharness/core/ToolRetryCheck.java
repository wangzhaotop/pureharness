package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.RetryingTool;
import cn.codez.pureharness.core.tools.WebFetchTool;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 工具级重试的验收。
 * <p>
 * 主体用"会炸的假工具"——要测的是重试判断和次数，不是 HTTP，假工具能精确控制
 * "第几次抛什么错"。最后一条打本地 {@link HttpServer}，确认真实的
 * {@code web_fetch} 在 500 之后确实又被抓了一次（消息匹配那一步是真的有效）。
 * <p>
 * 重点验四件事：<b>暂时性故障会不会重试</b>、<b>4xx 会不会被误重试</b>、
 * <b>连续失败是不是最多 maxAttempts 次</b>、<b>写操作和中断一次都不重试</b>。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class ToolRetryCheck {

    private static int passed;
    private static int failed;

    private ToolRetryCheck() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("ToolRetryCheck —— 工具级重试");
        System.out.println();

        testTransientThenSuccess();
        testClientErrorNotRetried();
        testGiveUpAfterMaxAttempts();
        testBackoff();
        testInterruptedNotRetried();
        testWriteToolNotRetried();
        testDelegation();
        testRegistryKeepsLastError();
        testRealWebFetch();

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ============================================================
    // ① 暂时性故障 → 重试后成功
    // ============================================================

    private static void testTransientThenSuccess() throws Exception {
        System.out.println("① HTTP 500 一次后成功");
        ScriptedTool flaky = new ScriptedTool("web_fetch", Risk.MEDIUM, "HTTP 200 · text/html\n正文内容",
                new IllegalArgumentException("HTTP 500：https://example.com/a"));
        RetryingTool tool = new RetryingTool(flaky, 3, 0);

        String result = execute(tool, "https://example.com/a");
        if (result == null) {
            check("应该在第 2 次成功", false);
            return;
        }
        System.out.println(indent(result));
        check("总共调用了 2 次", flaky.calls() == 2);
        check("结果前面有重试提示", result.startsWith("（web_fetch 第 2 次尝试成功）\n"));
        check("提示里说明是第几次", result.contains("第 2 次尝试成功"));
        check("正文原样保留", result.endsWith("HTTP 200 · text/html\n正文内容"));

        // 超时类也是暂时性故障
        System.out.println();
        System.out.println("② 连接超时后成功");
        ScriptedTool timedOut = new ScriptedTool("web_fetch", Risk.MEDIUM, "ok",
                new HttpTimeoutException("request timed out"));
        RetryingTool retrying = new RetryingTool(timedOut, 3, 0);
        String recovered = execute(retrying, "https://example.com/slow");
        check("超时被重试", timedOut.calls() == 2 && recovered != null);
        check("超时重试也有提示", recovered != null && recovered.startsWith("（web_fetch 第 2 次尝试成功）"));

        // IOException 是最常见的暂时性故障（连接被重置）
        System.out.println();
        System.out.println("③ IOException 后成功");
        ScriptedTool reset = new ScriptedTool("web_fetch", Risk.MEDIUM, "ok",
                new IOException("connection reset"));
        RetryingTool resetRetry = new RetryingTool(reset, 3, 0);
        execute(resetRetry, "https://example.com/reset");
        check("IOException 被重试", reset.calls() == 2);
    }

    // ============================================================
    // ④ 普通 4xx 不重试
    // ============================================================

    private static void testClientErrorNotRetried() throws Exception {
        System.out.println();
        System.out.println("④ HTTP 400 不重试");
        ScriptedTool client = new ScriptedTool("web_fetch", Risk.MEDIUM, "不该被调用",
                new IllegalArgumentException("HTTP 400：https://example.com/bad"));
        RetryingTool tool = new RetryingTool(client, 3, 0);

        try {
            tool.execute(Map.of("url", "https://example.com/bad"));
            check("400 应该直接失败", false);
        } catch (IllegalArgumentException e) {
            System.out.println("   " + e.getMessage());
            check("只在 1 次尝试后放弃", client.calls() == 1);
            check("错误消息原样抛出", "HTTP 400：https://example.com/bad".equals(e.getMessage()));
        }

        // 参数错误（根本不是 HTTP 问题）也不能重试
        System.out.println();
        System.out.println("⑤ 参数错误不重试");
        ScriptedTool badArgs = new ScriptedTool("web_fetch", Risk.MEDIUM, "不该被调用",
                new IllegalArgumentException("缺少必填参数：url"));
        RetryingTool argTool = new RetryingTool(badArgs, 3, 0);
        try {
            argTool.execute(Map.of());
            check("参数错误应该失败", false);
        } catch (IllegalArgumentException e) {
            check("参数错误不重试", badArgs.calls() == 1);
            check("给出可读错误", e.getMessage().contains("缺少必填参数"));
        }
    }

    // ============================================================
    // ⑥ 连续失败 → 最多 maxAttempts 次
    // ============================================================

    private static void testGiveUpAfterMaxAttempts() throws Exception {
        System.out.println();
        System.out.println("⑥ 连续失败最多尝试 maxAttempts 次");
        ScriptedTool broken = new ScriptedTool("web_fetch", Risk.MEDIUM, "不该被调用",
                new IllegalArgumentException("HTTP 503：第 1 次"),
                new IllegalArgumentException("HTTP 503：第 2 次"),
                new IllegalArgumentException("HTTP 503：第 3 次"),
                new IllegalArgumentException("HTTP 503：第 4 次（不该被调用）"));
        RetryingTool tool = new RetryingTool(broken, 3, 0);

        try {
            tool.execute(Map.of("url", "https://example.com/down"));
            check("全失败应该抛异常", false);
        } catch (IllegalArgumentException e) {
            System.out.println("   " + e.getMessage());
            check("正好尝试 3 次", broken.calls() == 3);
            check("抛出的是最后一次异常", "HTTP 503：第 3 次".equals(e.getMessage()));
        }
    }

    // ============================================================
    // ⑦ 退避：300ms 起，之后翻倍
    // ============================================================

    private static void testBackoff() throws Exception {
        System.out.println();
        System.out.println("⑦ 指数退避");
        // 默认构造 = 3 次尝试、首次退避 300ms：一次失败一次成功 → 应该等 300ms 左右
        ScriptedTool once = new ScriptedTool("web_fetch", Risk.MEDIUM, "ok",
                new IOException("boom"));
        long started = System.nanoTime();
        execute(new RetryingTool(once), "https://example.com/backoff");
        long defaultElapsed = millisSince(started);
        System.out.println("   默认退避实测 " + defaultElapsed + "ms");
        check("默认构造至少等 300ms", defaultElapsed >= 300);

        // 自定义 80ms：失败两次后成功 → 80 + 160 = 240ms，退避确实是翻倍的
        ScriptedTool twice = new ScriptedTool("web_fetch", Risk.MEDIUM, "ok",
                new IOException("boom-1"), new IOException("boom-2"));
        long startCustom = System.nanoTime();
        execute(new RetryingTool(twice, 3, 80), "https://example.com/backoff");
        long customElapsed = millisSince(startCustom);
        System.out.println("   80ms 起退避实测 " + customElapsed + "ms（期望 ≥ 240ms）");
        check("两次重试的退避是 80+160", customElapsed >= 240);
        check("只调用了 3 次", twice.calls() == 3);
    }

    // ============================================================
    // ⑧ 中断不重试
    // ============================================================

    private static void testInterruptedNotRetried() throws Exception {
        System.out.println();
        System.out.println("⑧ 被中断不重试");
        // WebFetchTool 把 InterruptedException 包成 IllegalStateException
        ScriptedTool interrupted = new ScriptedTool("web_fetch", Risk.MEDIUM, "不该被调用",
                new IllegalStateException("抓取被中断：https://example.com/c", new InterruptedException()));
        RetryingTool tool = new RetryingTool(interrupted, 3, 0);

        try {
            tool.execute(Map.of("url", "https://example.com/c"));
            check("中断应该失败", false);
        } catch (IllegalStateException e) {
            System.out.println("   " + e.getMessage());
            check("中断只尝试 1 次", interrupted.calls() == 1);
            check("中断原因没被吞掉", e.getCause() instanceof InterruptedException);
        }
    }

    // ============================================================
    // ⑨ 写操作一次都不重试
    // ============================================================

    private static void testWriteToolNotRetried() throws Exception {
        System.out.println();
        System.out.println("⑨ 高风险（写）工具不重试");
        ScriptedTool writer = new ScriptedTool("fs_write", Risk.HIGH, "写完了",
                new IOException("磁盘打嗝"));
        RetryingTool tool = new RetryingTool(writer, 3, 0);

        try {
            tool.execute(Map.of("path", "a.txt", "content", "x"));
            check("写失败应该抛异常", false);
        } catch (IOException e) {
            check("写操作只跑了 1 次", writer.calls() == 1);
            check("错误原样抛出", "磁盘打嗝".equals(e.getMessage()));
        }

        // 只读网络工具（MEDIUM）在同样的错误下会重试——对照上一条，说明不是"全都不重试"
        ScriptedTool reader = new ScriptedTool("web_fetch", Risk.MEDIUM, "ok",
                new IOException("同样的错"));
        execute(new RetryingTool(reader, 3, 0), "https://example.com/x");
        check("同一错误，只读工具仍会重试", reader.calls() == 2);
    }

    // ============================================================
    // ⑩ 元信息原样委托
    // ============================================================

    private static void testDelegation() throws Exception {
        System.out.println();
        System.out.println("⑩ name / description / parameters / risk 委托");
        ScriptedTool delegate = new ScriptedTool("web_fetch", Risk.MEDIUM, "ok");
        RetryingTool wrapped = new RetryingTool(delegate);

        check("name 委托", "web_fetch".equals(wrapped.name()));
        check("description 委托", delegate.description().equals(wrapped.description()));
        check("parameters 委托", delegate.parameters().equals(wrapped.parameters()));
        check("risk 委托", wrapped.risk(Map.of()) == Risk.MEDIUM);
        System.out.println("   " + wrapped.name() + " / " + wrapped.risk(Map.of()));
    }

    // ============================================================
    // ⑪ 注册表里的统一错误行为不变
    // ============================================================

    private static void testRegistryKeepsLastError() throws Exception {
        System.out.println();
        System.out.println("⑪ 全失败时注册表照旧转成文字");
        ScriptedTool broken = new ScriptedTool("web_fetch", Risk.MEDIUM, "不该被调用",
                new IOException("连不上对端（第 1 次）"),
                new IOException("连不上对端（第 2 次）"));
        ToolRegistry registry = new ToolRegistry()
                .register(new RetryingTool(broken, 2, 0));

        String result = registry.execute("web_fetch", "{\"url\":\"https://example.com/x\"}");
        System.out.println("   " + result);
        check("错误以「错误：」开头", result.startsWith("错误："));
        check("保留最后一次异常信息", "错误：连不上对端（第 2 次）".equals(result));
        check("注册表这一层也只试了 2 次", broken.calls() == 2);
    }

    // ============================================================
    // ⑫ 真实链路：本地服务先 500 再 200
    // ============================================================

    private static void testRealWebFetch() throws Exception {
        System.out.println();
        System.out.println("⑫ 真 web_fetch 遇到 500 会再抓一次");
        AtomicInteger hits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/flaky", exchange -> {
            if (hits.incrementAndGet() == 1) {
                respond(exchange, 500, "<html><body>第一次故意 500</body></html>");
            } else {
                respond(exchange, 200, "<html><head><title>好了</title></head><body>正文</body></html>");
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            // 本地服务在回环地址上，必须显式放行内网
            RetryingTool tool = new RetryingTool(new WebFetchTool(true), 3, 0);
            String result = tool.execute(Map.of("url", base + "/flaky"));
            System.out.println(indent(result));
            check("服务端总共收到 2 次请求", hits.get() == 2);
            check("结果带重试提示", result.startsWith("（web_fetch 第 2 次尝试成功）"));
            check("抓到了正文", result.contains("正文"));
        } finally {
            server.stop(0);
        }
    }

    // ============================================================
    // 工具与辅助
    // ============================================================

    /** 按剧本出错的假工具：第 n 次调用抛 script[n-1]，剧本用完后返回 Ok 文本。 */
    private static final class ScriptedTool implements Tool {

        private final String name;
        private final Risk risk;
        private final String answer;
        private final List<Exception> script;
        private final AtomicInteger calls = new AtomicInteger();

        ScriptedTool(String name, Risk risk, String answer, Exception... script) {
            this.name = name;
            this.risk = risk;
            this.answer = answer;
            this.script = List.of(script);
        }

        int calls() {
            return calls.get();
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return "测试用的假工具，按剧本抛异常";
        }

        @Override
        public Map<String, Object> parameters() {
            return Schema.object()
                    .string("url", "地址", true)
                    .build();
        }

        @Override
        public Risk risk(Map<String, Object> arguments) {
            return risk;
        }

        @Override
        public String execute(Map<String, Object> arguments) throws Exception {
            int call = calls.incrementAndGet();
            if (call <= script.size()) {
                throw script.get(call - 1);
            }
            return answer;
        }
    }

    /** 跑一次工具，失败打印原因并返回 null（不算通过，也不算失败——调用方各自断言）。 */
    private static String execute(Tool tool, String url) {
        try {
            return tool.execute(Map.of("url", url));
        } catch (Exception e) {
            System.out.println("   调用失败：" + e);
            return null;
        }
    }

    private static long millisSince(long nanoTime) {
        return (System.nanoTime() - nanoTime) / 1_000_000L;
    }

    private static String indent(String text) {
        return text.lines().limit(4)
                .map(line -> "   " + line)
                .reduce((a, b) -> a + "\n" + b)
                .orElse("   （空）");
    }

    /** 本地假网页：固定 text/html，body 用 UTF-8 写出去。 */
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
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