package cn.codez.pureharness.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * MCP HTTP 的 OAuth token 提供者。
 * <p>
 * 支持三条路：
 * <ul>
 *   <li><b>client_credentials</b>：机器对机器，直接 POST token 端点</li>
 *   <li><b>authorization_code + PKCE</b>：起一个本地回调服务，打开浏览器授权，
 *       拿 code 换 token——这是 MCP 规范里最常见的用户授权流程</li>
 *   <li><b>refresh_token</b>：过期自动刷新</li>
 * </ul>
 * token 默认缓存到 {@code ~/.pureharness/mcp-oauth.json}（权限 600），
 * 下次启动不用重新授权。{@code cacheTokens=false} 可关闭。
 * <p>
 * <b>不要把这个类当成完整 OAuth 实现</b>：动态客户端注册（DCR）、
 * protected-resource-metadata 自动发现、设备码流程都没做。配置里显式给
 * authorizationUrl / tokenUrl / clientId，适合自建或已知的 MCP server。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class OAuthTokenProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final Path CACHE_FILE =
            Path.of(System.getProperty("user.home"), ".pureharness", "mcp-oauth.json");

    private final String serverName;
    private final OAuthConfig config;
    private final String resource;
    private final HttpClient http;

    private String accessToken;
    private String refreshToken;
    private long expiresAt;
    private boolean cacheLoaded;

    public OAuthTokenProvider(String serverName, OAuthConfig config, String serverUrl) {
        this.serverName = serverName;
        this.config = config;
        this.resource = !blank(config.resource()) ? config.resource() : serverUrl;
        this.accessToken = blank(config.accessToken()) ? null : config.accessToken();
        this.refreshToken = blank(config.refreshToken()) ? null : config.refreshToken();
        if (this.accessToken != null) {
            this.expiresAt = Long.MAX_VALUE;   // 静态 token 不知道过期时间，先一直用，401 再换
        }
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /** 拿一个可用的 access token；过期会自动刷新或重新授权。 */
    public synchronized String accessToken() throws Exception {
        if (!cacheLoaded) {
            loadCache();
        }
        long now = System.currentTimeMillis();
        if (accessToken != null && (expiresAt == 0 || expiresAt > now + 60_000)) {
            return accessToken;
        }
        if (refreshToken != null) {
            try {
                applyToken(postToken(refreshForm()));
                return accessToken;
            } catch (Exception e) {
                System.err.println("[mcp:" + serverName + "] OAuth 刷新失败，尝试重新获取："
                        + e.getMessage());
                refreshToken = null;
            }
        }
        if (config.authorizationCode()) {
            applyToken(postToken(authorizationCodeForm()));
        } else {
            applyToken(postToken(clientCredentialsForm()));
        }
        return accessToken;
    }

    /** 401 时调用：丢掉 access token，保留 refresh token。下次 accessToken() 会重新获取。 */
    public synchronized void invalidate() {
        accessToken = null;
        expiresAt = 0;
        saveCache();
    }

    // ============================================================
    // 三种 grant
    // ============================================================

    private Map<String, String> clientCredentialsForm() {
        require(config.tokenUrl(), "oauth.tokenUrl");
        require(config.clientId(), "oauth.clientId");
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "client_credentials");
        addScope(form);
        addExtra(form);
        return form;
    }

    private Map<String, String> refreshForm() {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refreshToken);
        addScope(form);
        addExtra(form);
        return form;
    }

    private Map<String, String> authorizationCodeForm() throws Exception {
        require(config.authorizationUrl(), "oauth.authorizationUrl");
        require(config.tokenUrl(), "oauth.tokenUrl");
        require(config.clientId(), "oauth.clientId");

        String state = randomToken(16);
        String verifier = randomToken(32);
        String challenge = base64Url(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.UTF_8)));

        HttpServer server = callbackServer();
        String redirectUri = redirectUri(server);
        CompletableFuture<String> codeFuture = new CompletableFuture<>();
        server.createContext(callbackPath(), exchange ->
                handleCallback(exchange, state, codeFuture));
        server.start();

        try {
            String authorizationUrl = authorizationUrl(redirectUri, state, challenge);
            System.err.println("[mcp:" + serverName + "] 需要 OAuth 授权，请在浏览器完成：");
            System.err.println("  " + authorizationUrl);
            openBrowser(authorizationUrl);
            String code = codeFuture.get(120, TimeUnit.SECONDS);

            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "authorization_code");
            form.put("code", code);
            form.put("redirect_uri", redirectUri);
            form.put("code_verifier", verifier);
            addExtra(form);
            return form;
        } catch (Exception e) {
            throw new IOException("OAuth 授权失败：" + e.getMessage(), e);
        } finally {
            server.stop(0);
        }
    }

    private HttpServer callbackServer() throws IOException {
        int port = 0;
        if (!blank(config.redirectUri())) {
            URI uri = URI.create(config.redirectUri());
            if (uri.getPort() > 0) {
                port = uri.getPort();
            }
        }
        return HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
    }

    private String redirectUri(HttpServer server) {
        if (!blank(config.redirectUri())) {
            return config.redirectUri();
        }
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/callback";
    }

    private String callbackPath() {
        if (!blank(config.redirectUri())) {
            String path = URI.create(config.redirectUri()).getPath();
            if (path != null && !path.isBlank()) {
                return path;
            }
        }
        return "/callback";
    }

    private String authorizationUrl(String redirectUri, String state, String challenge) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", config.clientId());
        query.put("redirect_uri", redirectUri);
        query.put("state", state);
        query.put("code_challenge", challenge);
        query.put("code_challenge_method", "S256");
        if (config.scopes() != null && !config.scopes().isEmpty()) {
            query.put("scope", String.join(" ", config.scopes()));
        }
        if (!blank(config.audience())) {
            query.put("audience", config.audience());
        }
        if (!blank(resource)) {
            query.put("resource", resource);
        }
        String base = config.authorizationUrl();
        return base + (base.contains("?") ? "&" : "?") + formEncode(query);
    }

    private void handleCallback(HttpExchange exchange, String expectedState,
                                CompletableFuture<String> future) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        boolean ok;
        String error = query.get("error");
        if (error != null) {
            future.completeExceptionally(new IOException(error + " "
                    + query.getOrDefault("error_description", "")));
            ok = false;
        } else if (!expectedState.equals(query.get("state"))) {
            future.completeExceptionally(new IOException("OAuth state 不匹配"));
            ok = false;
        } else {
            String code = query.get("code");
            if (blank(code)) {
                future.completeExceptionally(new IOException("回调没有 code"));
                ok = false;
            } else {
                future.complete(code);
                ok = true;
            }
        }
        byte[] body = ("<html><body style=\"font-family:system-ui;padding:40px\">"
                + (ok ? "授权完成，可以关闭这个窗口了。" : "授权失败，请回终端查看错误。")
                + "</body></html>").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    // ============================================================
    // token 端点
    // ============================================================

    private Map<String, Object> postToken(Map<String, String> form) throws Exception {
        boolean basic = !blank(config.clientSecret())
                && !"post".equalsIgnoreCase(config.tokenAuth());
        if (!basic) {
            form.put("client_id", config.clientId());
            if (!blank(config.clientSecret())) {
                form.put("client_secret", config.clientSecret());
            }
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(config.tokenUrl()))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(formEncode(form)));
        if (basic) {
            String raw = config.clientId() + ":" + config.clientSecret();
            builder.header("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
        }

        HttpResponse<String> response = http.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("OAuth token 端点返回 " + response.statusCode()
                    + "：" + clip(response.body()));
        }
        Map<String, Object> token = MAPPER.readValue(response.body(), MAP_TYPE);
        if (token.get("error") != null) {
            throw new IOException("OAuth 错误：" + token.get("error") + " "
                    + token.getOrDefault("error_description", ""));
        }
        return token;
    }

    private void applyToken(Map<String, Object> token) throws IOException {
        String value = str(token.get("access_token"));
        if (blank(value)) {
            throw new IOException("OAuth 响应里没有 access_token");
        }
        accessToken = value;
        String nextRefresh = str(token.get("refresh_token"));
        if (!blank(nextRefresh)) {
            refreshToken = nextRefresh;
        }
        long expiresIn = longOf(token.get("expires_in"), 3600);
        expiresAt = System.currentTimeMillis() + expiresIn * 1000L;
        saveCache();
    }

    // ============================================================
    // token 缓存
    // ============================================================

    private void loadCache() {
        cacheLoaded = true;
        if (!config.cacheTokens() || !Files.exists(CACHE_FILE)) {
            return;
        }
        try {
            Map<String, Object> root = MAPPER.readValue(Files.readString(CACHE_FILE,
                    StandardCharsets.UTF_8), MAP_TYPE);
            Object value = root.get(cacheKey());
            if (value instanceof Map<?, ?> map) {
                String token = str(map.get("access_token"));
                if (!blank(token)) {
                    accessToken = token;
                }
                String refresh = str(map.get("refresh_token"));
                if (!blank(refresh)) {
                    refreshToken = refresh;
                }
                expiresAt = longOf(map.get("expires_at"), 0);
            }
        } catch (Exception e) {
            System.err.println("[mcp:" + serverName + "] 读 OAuth 缓存失败：" + e.getMessage());
        }
    }

    private void saveCache() {
        if (!config.cacheTokens()) {
            return;
        }
        try {
            Map<String, Object> root = new LinkedHashMap<>();
            if (Files.exists(CACHE_FILE)) {
                try {
                    root.putAll(MAPPER.readValue(Files.readString(CACHE_FILE,
                            StandardCharsets.UTF_8), MAP_TYPE));
                } catch (Exception ignored) {
                    // 缓存文件坏了就重建
                }
            }
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("access_token", accessToken);
            if (refreshToken != null) {
                value.put("refresh_token", refreshToken);
            }
            value.put("expires_at", expiresAt);
            root.put(cacheKey(), value);

            Files.createDirectories(CACHE_FILE.getParent());
            Files.writeString(CACHE_FILE, MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(root), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(CACHE_FILE,
                        PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Windows 等不支持 POSIX 权限的平台上跳过
            }
        } catch (Exception e) {
            System.err.println("[mcp:" + serverName + "] 写 OAuth 缓存失败：" + e.getMessage());
        }
    }

    private String cacheKey() {
        List<String> scopes = config.scopes() == null ? List.of() : config.scopes();
        return config.tokenUrl() + "|" + config.clientId() + "|"
                + String.join(",", scopes) + "|" + (resource == null ? "" : resource);
    }

    // ============================================================
    // 工具
    // ============================================================

    private void addScope(Map<String, String> form) {
        if (config.scopes() != null && !config.scopes().isEmpty()) {
            form.put("scope", String.join(" ", config.scopes()));
        }
    }

    private void addExtra(Map<String, String> form) {
        if (!blank(config.audience())) {
            form.put("audience", config.audience());
        }
        if (!blank(resource)) {
            form.put("resource", resource);
        }
    }

    private static String randomToken(int bytes) {
        byte[] buffer = new byte[bytes];
        new SecureRandom().nextBytes(buffer);
        return base64Url(buffer);
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String formEncode(Map<String, String> form) {
        StringBuilder out = new StringBuilder();
        form.forEach((key, value) -> {
            if (value == null) {
                return;
            }
            if (out.length() > 0) {
                out.append('&');
            }
            out.append(URLEncoder.encode(key, StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        });
        return out.toString();
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            out.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception ignored) {
            // headless / 无桌面环境，退到命令行
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            ProcessBuilder builder = os.contains("mac")
                    ? new ProcessBuilder("open", url)
                    : new ProcessBuilder("xdg-open", url);
            builder.redirectErrorStream(true);
            builder.start();
        } catch (Exception e) {
            System.err.println("[mcp] 无法自动打开浏览器，请手动复制上面的 URL");
        }
    }

    private static void require(String value, String name) {
        if (blank(value)) {
            throw new IllegalArgumentException("OAuth 配置缺少 " + name);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long longOf(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String clip(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 300 ? text.substring(0, 300) + "…" : text;
    }
}
