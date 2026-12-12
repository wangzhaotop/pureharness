package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.WebFetchTool;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * web_fetch 的验收。
 * <p>
 * 全部打本地 {@link HttpServer}，不联网、不依赖任何外部站点。
 * 重点验四件事：<b>HTML 能不能转成正文</b>、<b>重定向会不会被跟丢/跟循环</b>、
 * <b>大响应会不会撑爆上下文</b>、<b>内网地址会不会被 SSRF 检查拦住</b>。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class WebFetchCheck {

    private static int passed;
    private static int failed;

    private WebFetchCheck() {
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        String html = "<!doctype html><html><head><title>测试 &amp; 页面</title>"
                + "<style>body{color:red}</style><script>alert('x')</script></head>"
                + "<body><h1>标题</h1><p>第一段&nbsp;文字 &lt;tag&gt;</p>"
                + "<p>第二段 &#20320;&#22909; &#x4E16;&#x754C;</p></body></html>";

        server.createContext("/hello", exchange ->
                respond(exchange, 200, "text/html; charset=UTF-8", html.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/json", exchange ->
                respond(exchange, 200, "application/json; charset=UTF-8",
                        "{\"ok\":true}".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/binary", exchange ->
                respond(exchange, 200, "application/octet-stream", new byte[]{1, 2, 3, 4}));
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/hello");
            respond(exchange, 302, "text/plain", new byte[0]);
        });
        server.createContext("/loop", exchange -> {
            exchange.getResponseHeaders().add("Location", "/loop");
            respond(exchange, 302, "text/plain", new byte[0]);
        });
        server.createContext("/404", exchange ->
                respond(exchange, 404, "text/plain; charset=UTF-8",
                        "not found".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/big", exchange ->
                respond(exchange, 200, "text/plain; charset=UTF-8",
                        "a".repeat(12000).getBytes(StandardCharsets.UTF_8)));
        server.createContext("/gbk", exchange ->
                respond(exchange, 200, "text/plain; charset=GBK",
                        "你好，世界".getBytes(Charset.forName("GBK"))));
        server.createContext("/empty", exchange ->
                respond(exchange, 204, "text/plain", new byte[0]));

        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            run(base, server.getAddress().getPort());
        } finally {
            server.stop(0);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(String base, int port) throws Exception {
        // 本地测试服务在回环地址上，必须显式放行内网
        WebFetchTool fetch = new WebFetchTool(true);
        System.out.println("WebFetchCheck —— 网页抓取");
        System.out.println("本地服务：" + base);
        System.out.println();

        // ========== ① HTML → 正文 ==========
        System.out.println("① HTML 转正文");
        String hello = fetch.execute(Map.of("url", base + "/hello"));
        System.out.println(indent(hello));
        check("报告 HTTP 200", hello.contains("HTTP 200"));
        check("报告内容类型", hello.contains("text/html"));
        check("提取 title 并解码实体", hello.contains("标题：测试 & 页面"));
        check("保留正文并解码 &lt;", hello.contains("第一段 文字 <tag>"));
        check("解码数字实体", hello.contains("第二段 你好 世界"));
        check("不包含 script 内容", !hello.contains("alert"));
        check("不包含 style 内容", !hello.contains("color:red"));
        check("不包含 HTML 标签", !hello.contains("<p>") && !hello.contains("<h1>"));

        // ========== ② JSON 原样返回 ==========
        System.out.println();
        System.out.println("② JSON 不转 HTML");
        String json = fetch.execute(Map.of("url", base + "/json"));
        System.out.println("   " + json.lines().findFirst().orElse(""));
        check("JSON 正文原样保留", json.contains("{\"ok\":true}"));

        // ========== ③ 二进制拒绝 ==========
        System.out.println();
        System.out.println("③ 二进制类型拒绝");
        try {
            fetch.execute(Map.of("url", base + "/binary"));
            check("二进制类型应该报错", false);
        } catch (IllegalArgumentException e) {
            check("二进制类型被拒", e.getMessage().contains("不支持的内容类型"));
            System.out.println("   " + e.getMessage());
        }

        // ========== ④ 重定向 ==========
        System.out.println();
        System.out.println("④ 重定向");
        String redirected = fetch.execute(Map.of("url", base + "/redirect"));
        check("跟随 302 到最终页面", redirected.contains("第一段"));
        check("最终 URL 是 /hello", redirected.contains(base + "/hello"));

        try {
            fetch.execute(Map.of("url", base + "/loop"));
            check("重定向循环应该报错", false);
        } catch (IllegalArgumentException e) {
            check("重定向循环被拦住", e.getMessage().contains("重定向超过"));
            System.out.println("   " + e.getMessage());
        }

        // ========== ⑤ HTTP 错误 ==========
        System.out.println();
        System.out.println("⑤ HTTP 错误码");
        try {
            fetch.execute(Map.of("url", base + "/404"));
            check("404 应该报错", false);
        } catch (IllegalArgumentException e) {
            check("404 报出状态码", e.getMessage().contains("HTTP 404"));
        }

        // ========== ⑥ 大小截断 ==========
        System.out.println();
        System.out.println("⑥ 输出截断");
        String big = fetch.execute(Map.of("url", base + "/big"));
        check("正文截断到 8000 字符", big.contains("已截断"));
        check("截断提示带原长度", big.contains("12000 字符"));
        check("实际正文不超过 8000 字符", big.lines()
                .filter(line -> line.chars().allMatch(c -> c == 'a'))
                .allMatch(line -> line.length() <= 8000));

        // ========== ⑦ 字符集 ==========
        System.out.println();
        System.out.println("⑦ 按 Content-Type 的 charset 解码");
        String gbk = fetch.execute(Map.of("url", base + "/gbk"));
        check("GBK 正确解码", gbk.contains("你好，世界"));

        // ========== ⑧ 空响应 ==========
        System.out.println();
        System.out.println("⑧ 204 没有正文");
        String empty = fetch.execute(Map.of("url", base + "/empty"));
        check("204 给出可读提示", empty.contains("没有可提取的正文"));

        // ========== ⑨ 协议与 SSRF ==========
        System.out.println();
        System.out.println("⑨ 协议与 SSRF 边界");

        try {
            fetch.execute(Map.of("url", "file:///etc/passwd"));
            check("file 协议应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("只允许 http/https", e.getMessage().contains("只支持 http/https"));
        }

        try {
            fetch.execute(Map.of("url", "http://user:pass@127.0.0.1:" + port + "/hello"));
            check("带用户名密码应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("拒绝 URL 里的用户名密码", e.getMessage().contains("不允许带用户名密码"));
        }

        try {
            fetch.execute(Map.of("url", "不是 URL"));
            check("非法 URL 应该被拒", false);
        } catch (IllegalArgumentException e) {
            check("非法 URL 给出可读错误", e.getMessage().contains("URL 格式不对"));
        }

        // 默认构造：禁止内网。本地测试服务正好是回环地址，拿来当靶子
        WebFetchTool strict = new WebFetchTool();
        try {
            strict.execute(Map.of("url", base + "/hello"));
            check("默认应该拒绝回环地址", false);
        } catch (IllegalArgumentException e) {
            check("默认拒绝回环地址", e.getMessage().contains("拒绝访问内网"));
            System.out.println("   " + e.getMessage());
        }

        try {
            strict.execute(Map.of("url", "http://localhost:" + port + "/hello"));
            check("默认应该拒绝 localhost", false);
        } catch (IllegalArgumentException e) {
            check("默认拒绝 localhost", e.getMessage().contains("拒绝访问内网"));
        }

        // ========== ⑩ 缺参数 ==========
        System.out.println();
        System.out.println("⑩ 缺参数");
        try {
            fetch.execute(Map.of());
            check("缺 url 应该报错", false);
        } catch (IllegalArgumentException e) {
            check("缺 url 给出可读错误", e.getMessage().contains("缺少必填参数"));
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        if (body.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static String indent(String text) {
        return text.lines().limit(4)
                .map(line -> "   " + line)
                .reduce((a, b) -> a + "\n" + b)
                .orElse("   （空）");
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
