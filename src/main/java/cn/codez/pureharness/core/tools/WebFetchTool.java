package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 抓一个网页，转成纯文本。
 * <p>
 * <b>为什么不用 {@code BodyHandlers.ofString()}</b>：它会把整个响应体一次性读进内存。
 * 模型随手给一个 200MB 的日志链接，你的进程就没了。这里用流式读取，只留前
 * {@value #MAX_BYTES} 字节，超了直接截断。
 * <p>
 * <b>为什么默认禁止内网地址</b>：这个工具跑在用户自己的机器上。模型（或者诱导它的人）
 * 完全可以让你抓 {@code http://127.0.0.1:8080/admin}——那是用户本机的管理后台，
 * 也可能是这个 harness 自己的 Web 服务。这叫 SSRF（服务端请求伪造），
 * 是"给模型一个 URL 参数"最容易被忽略的洞。默认拒绝回环、内网、链路本地地址，
 * 测试或本地开发时用 {@link #WebFetchTool(boolean)} 显式放行。
 * <p>
 * <b>为什么手动跟随重定向</b>：{@link HttpClient.Redirect#NORMAL} 会自己跳，
 * 但跳转目标不会再过一次内网检查——公网域名 302 到 {@code 127.0.0.1} 就绕过去了。
 * 这里用 {@link HttpClient.Redirect#NEVER}，每一跳都重新校验。
 * <p>
 * <b>HTML → 文本是正则做的</b>，不是浏览器。它不执行 JavaScript，也不解析 CSS，
 * 对付文档站、博客、新闻页足够；SPA 页面抓回来可能只有一句"请启用 JavaScript"。
 * 真要做渲染，得上无头浏览器——那是另一个量级的依赖。
 * <p>
 * <b>超时的边界</b>：{@link HttpRequest#timeout} 管到"响应头到达"。正文是流式读的，
 * 按字节上限截断，但一个慢速滴流的服务端仍可能把循环拖住。真实产品还需要总时限
 * 或看门狗；这里把边界说清楚，不假装它不存在。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class WebFetchTool implements Tool {

    /** 最多读 2MB。超过这个量的"网页"基本不是给人看的。 */
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /** 回填给模型的正文上限。一个网页 8000 字符已经够长，再多就是烧 token。 */
    private static final int MAX_CHARS = 8000;

    /** 最多跟 5 跳。正常站点 1-2 跳，5 跳还到不了就是循环或恶意。 */
    private static final int MAX_REDIRECTS = 5;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);

    private static final Pattern CHARSET = Pattern.compile("charset=([^;\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern SCRIPT_STYLE = Pattern.compile(
            "(?is)<(script|style|noscript|template|svg)[^>]*>.*?</\\1>");
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern BLOCK = Pattern.compile(
            "(?i)</?(p|div|section|article|header|footer|main|aside|nav|h[1-6]|li|tr|br|hr"
                    + "|blockquote|pre|table|thead|tbody|ul|ol|dl|dt|dd|figure|figcaption"
                    + "|form|fieldset|address)[^>]*>");
    private static final Pattern TAG = Pattern.compile("(?s)<[^>]*>");
    private static final Pattern ENTITY = Pattern.compile("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);");
    private static final Pattern SPACES = Pattern.compile("[ \\t\\x0B\\f\\r]+");

    private final HttpClient http;
    private final boolean allowPrivateHosts;

    /** 默认构造：禁止内网地址。CLI / Web / 子代理都用这个。 */
    public WebFetchTool() {
        this(false);
    }

    /**
     * @param allowPrivateHosts 是否允许抓回环/内网地址。只给测试和本地开发用，
     *                          生产入口不要打开。
     */
    public WebFetchTool(boolean allowPrivateHosts) {
        this.allowPrivateHosts = allowPrivateHosts;
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                // 自己跟，才能在每一跳重新做内网检查
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String name() {
        return "web_fetch";
    }

    @Override
    public String description() {
        return "抓取一个 http/https 网页，去掉 script/style 和 HTML 标签，返回正文文本。"
                + "只抓静态 HTML，不执行 JavaScript；输出最多 " + MAX_CHARS + " 字符。"
                + "用于读文档、查资料，不要用它访问内网或本机地址。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("url", "完整 URL，必须以 http:// 或 https:// 开头", true)
                .build();
    }

    /**
     * 只读网络请求，不改本地状态。
     * <p>
     * 标 {@link Risk#MEDIUM} 而不是 LOW：URL 里可能带查询参数（把用户信息送给第三方），
     * 也可能间接访问到不该访问的服务。内网检查挡掉一大类，但它不是绝对边界——
     * "确认模式"下问一句仍然值得。
     */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.MEDIUM;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        URI uri = parseUrl(Args.require(args, "url"));

        for (int redirects = 0; ; redirects++) {
            checkUri(uri);

            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", "pureharness/1.0")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,"
                            + "text/plain;q=0.8,application/json;q=0.8,*/*;q=0.1")
                    .GET()
                    .build();

            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("抓取被中断：" + uri, e);
            }

            int status = response.statusCode();

            // ===== 重定向：自己跟，每一跳都要重新过内网检查 =====
            if (status >= 300 && status < 400) {
                String location = response.headers().firstValue("location").orElse(null);
                closeQuietly(response.body());
                if (location == null || location.isBlank()) {
                    throw new IllegalArgumentException("HTTP " + status + " 重定向缺少 Location：" + uri);
                }
                if (redirects >= MAX_REDIRECTS) {
                    throw new IllegalArgumentException("重定向超过 " + MAX_REDIRECTS + " 跳，疑似循环：" + uri);
                }
                uri = uri.resolve(location.strip());
                continue;
            }

            if (status < 200 || status >= 300) {
                closeQuietly(response.body());
                throw new IllegalArgumentException("HTTP " + status + "：" + uri);
            }

            String contentType = response.headers().firstValue("content-type").orElse("");
            String mediaType = mediaType(contentType);
            if (!isTextual(mediaType)) {
                closeQuietly(response.body());
                throw new IllegalArgumentException(
                        "不支持的内容类型：" + (mediaType.isEmpty() ? "(未知)" : mediaType)
                                + "。这个工具只抓文本/HTML/JSON/XML。");
            }

            byte[] bytes;
            try (InputStream body = response.body()) {
                bytes = readAtMost(body, MAX_BYTES);
            }

            boolean cutBytes = bytes.length > MAX_BYTES;
            int usable = Math.min(bytes.length, MAX_BYTES);
            String raw = new String(bytes, 0, usable, charsetOf(contentType));
            if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);   // 去掉 UTF-8 BOM
            }

            boolean html = isHtml(mediaType);
            String title = html ? titleOf(raw) : "";
            String content = html ? htmlToText(raw) : raw.strip();

            StringBuilder out = new StringBuilder();
            out.append("HTTP ").append(status)
                    .append(" · ").append(mediaType.isEmpty() ? "未知类型" : mediaType)
                    .append(" · ").append(usable).append(" 字节");
            if (cutBytes) {
                out.append("（超过 ").append(MAX_BYTES).append(" 字节，只读了前 ")
                        .append(MAX_BYTES).append("）");
            }
            if (!title.isBlank()) {
                out.append(" · 标题：").append(title);
            }
            out.append('\n').append(uri).append("\n\n");

            if (content.isBlank()) {
                out.append("（没有可提取的正文）");
                return out.toString();
            }
            if (content.length() > MAX_CHARS) {
                out.append(content, 0, MAX_CHARS)
                        .append("\n…（已截断，原文 ").append(content.length()).append(" 字符）");
            } else {
                out.append(content);
            }
            return out.toString();
        }
    }

    // ============================================================
    // URL 与网络边界
    // ============================================================

    private static URI parseUrl(String raw) {
        String text = raw.strip();
        if (text.length() > 2048) {
            throw new IllegalArgumentException("URL 太长（超过 2048 字符）");
        }
        try {
            return URI.create(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("URL 格式不对：" + raw);
        }
    }

    /** 协议 + 主机 + 内网检查。重定向的每一跳都会再走一遍。 */
    private void checkUri(URI uri) {
        String scheme = uri.getScheme();
        if (scheme == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("只支持 http/https，收到的是：" + uri);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL 缺少主机名：" + uri);
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("URL 不允许带用户名密码：" + host);
        }
        if (allowPrivateHosts) {
            return;
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (isPrivate(address)) {
                    throw new IllegalArgumentException(
                            "拒绝访问内网/本机地址：" + host + " → " + address.getHostAddress()
                                    + "（防 SSRF；本地调试请显式允许内网）");
                }
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("域名解析失败：" + host);
        }
    }

    /**
     * 回环、内网、链路本地、组播、保留段都算"私密"。
     * <p>
     * {@link InetAddress#isSiteLocalAddress()} 覆盖 IPv4 的 10/8、172.16/12、192.168/16，
     * 但 IPv6 的 {@code fc00::/7}（唯一本地地址）不在里面，得自己看前缀。
     */
    private static boolean isPrivate(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) {
            return (bytes[0] & 0xFE) == 0xFC;   // fc00::/7
        }
        int first = bytes[0] & 0xFF;
        int second = bytes[1] & 0xFF;
        return first == 0                              // 0.0.0.0/8
                || (first == 100 && second >= 64 && second <= 127);   // 100.64.0.0/10（CGNAT）
    }

    // ============================================================
    // 响应体：类型、字符集、大小
    // ============================================================

    /** 只看分号前的媒体类型，统一小写。 */
    private static String mediaType(String contentType) {
        int semicolon = contentType.indexOf(';');
        String type = semicolon >= 0 ? contentType.substring(0, semicolon) : contentType;
        return type.strip().toLowerCase(Locale.ROOT);
    }

    private static boolean isTextual(String mediaType) {
        if (mediaType.isEmpty()) {
            return true;   // 有些服务器不报 Content-Type，先按文本试
        }
        return mediaType.startsWith("text/")
                || mediaType.equals("application/json")
                || mediaType.equals("application/xml")
                || mediaType.equals("application/xhtml+xml")
                || mediaType.endsWith("+json")
                || mediaType.endsWith("+xml");
    }

    private static boolean isHtml(String mediaType) {
        return mediaType.equals("text/html")
                || mediaType.equals("application/xhtml+xml")
                || mediaType.endsWith("+html");
    }

    /** 从 Content-Type 里取 charset，取不到就 UTF-8。 */
    private static Charset charsetOf(String contentType) {
        Matcher matcher = CHARSET.matcher(contentType);
        if (matcher.find()) {
            String name = matcher.group(1).replace("\"", "").replace("'", "").strip();
            try {
                return Charset.forName(name);
            } catch (RuntimeException ignored) {
                // 服务器瞎写字符集，退回 UTF-8，别让整个抓取失败
            }
        }
        return StandardCharsets.UTF_8;
    }

    /** 读最多 {@code max + 1} 字节：多读的那 1 字节用来判断"是否被截断"。 */
    private static byte[] readAtMost(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        while (total <= max) {
            int read = in.read(buffer);
            if (read < 0) {
                break;
            }
            int keep = Math.min(read, max + 1 - total);
            out.write(buffer, 0, keep);
            total += keep;
            if (keep < read) {
                break;
            }
        }
        return out.toByteArray();
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // 关闭失败不影响主流程
        }
    }

    // ============================================================
    // HTML → 文本
    // ============================================================

    private static String titleOf(String html) {
        Matcher matcher = TITLE.matcher(html);
        if (!matcher.find()) {
            return "";
        }
        String title = decodeEntities(TAG.matcher(matcher.group(1)).replaceAll(" "));
        return title.strip().replaceAll("\\s+", " ");
    }

    /**
     * 极简 HTML 转正文，零依赖：
     * <ol>
     *   <li>整块删掉 script/style/noscript/template/svg 和注释——它们不是给人读的</li>
     *   <li>块级标签换成换行，行内标签换成空格</li>
     *   <li>先删标签再解实体：反过来会把 {@code &lt;div&gt;} 变成真标签</li>
     *   <li>折叠空白，但保留段落之间的一个空行</li>
     * </ol>
     */
    private static String htmlToText(String html) {
        String text = TITLE.matcher(html).replaceAll(" ");   // 标题已经单独放进头部，正文里不重复
        text = SCRIPT_STYLE.matcher(text).replaceAll(" ");
        text = COMMENT.matcher(text).replaceAll(" ");
        text = BLOCK.matcher(text).replaceAll("\n");
        text = TAG.matcher(text).replaceAll(" ");
        text = decodeEntities(text);
        text = SPACES.matcher(text).replaceAll(" ");
        return normalizeLines(text);
    }

    /** 逐行 strip，连续空行压成一个，去掉首尾空行。 */
    private static String normalizeLines(String text) {
        StringBuilder out = new StringBuilder();
        boolean lastBlank = true;   // 开头的空行直接吞掉
        for (String line : text.split("\n", -1)) {
            String stripped = line.strip();
            if (stripped.isEmpty()) {
                if (!lastBlank) {
                    out.append('\n');
                    lastBlank = true;
                }
            } else {
                out.append(stripped).append('\n');
                lastBlank = false;
            }
        }
        return out.toString().strip();
    }

    /**
     * 解 HTML 实体。命名实体只收常见的一批，其余交给数字实体；
     * 不认识的保持原样，不猜。
     */
    private static String decodeEntities(String text) {
        Matcher matcher = ENTITY.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String replacement = entity(matcher.group(1));
            matcher.appendReplacement(out,
                    Matcher.quoteReplacement(replacement == null ? matcher.group() : replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String entity(String token) {
        try {
            if (token.startsWith("#x") || token.startsWith("#X")) {
                return new String(Character.toChars(Integer.parseInt(token.substring(2), 16)));
            }
            if (token.startsWith("#")) {
                return new String(Character.toChars(Integer.parseInt(token.substring(1))));
            }
        } catch (RuntimeException ignored) {
            return null;   // 非法码点，保持原样
        }
        return switch (token.toLowerCase(Locale.ROOT)) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "apos" -> "'";
            case "nbsp" -> " ";
            case "mdash" -> "—";
            case "ndash" -> "–";
            case "hellip" -> "…";
            case "copy" -> "©";
            case "reg" -> "®";
            case "trade" -> "™";
            case "laquo" -> "«";
            case "raquo" -> "»";
            case "lsaquo" -> "‹";
            case "rsaquo" -> "›";
            case "middot" -> "·";
            case "bull" -> "•";
            case "times" -> "×";
            case "divide" -> "÷";
            case "plusmn" -> "±";
            case "deg" -> "°";
            case "micro" -> "µ";
            case "para" -> "¶";
            case "sect" -> "§";
            case "frac12" -> "½";
            case "frac14" -> "¼";
            case "frac34" -> "¾";
            case "sup2" -> "²";
            case "sup3" -> "³";
            case "euro" -> "€";
            case "pound" -> "£";
            case "yen" -> "¥";
            case "cent" -> "¢";
            case "iexcl" -> "¡";
            case "iquest" -> "¿";
            case "szlig" -> "ß";
            default -> null;
        };
    }
}
