package cn.codez.pureharness.mcp;

import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MCP 总管家：读 {@code mcp.json} → 连接所有 server → 把远端能力桥接成普通工具。
 * <p>
 * 配置格式直接兼容 Claude Desktop 的 {@code mcpServers}，用户可以把现成配置抄过来：
 * <pre>
 * {
 *   "mcpServers": {
 *     "filesystem": {
 *       "command": "npx",
 *       "args": ["-y", "@modelcontextprotocol/server-filesystem", "/path"],
 *       "env": {},
 *       "risk": "medium"
 *     },
 *     "remote": {
 *       "url": "https://example.com/mcp",
 *       "headers": {"Authorization": "Bearer ${MY_TOKEN}"}
 *     }
 *   }
 * }
 * </pre>
 * <b>一个 server 连不上不能拖垮整个应用</b>：错误记在状态里，其它 server 和本地工具照常工作。
 * <p>
 * <b>工具列表是会话级 ToolRegistry 的投影</b>：{@link #attach(ToolRegistry)} 会把当前
 * 所有 MCP 工具注册进去；{@code tools/list_changed} 时重新拉取并刷新所有挂过的注册表。
 * 用 {@link WeakHashMap} 挂注册表，避免 Web 会话被管理器强引用泄漏。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class McpManager implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern ENV = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");

    /**
     * 要读的配置文件，按优先级从低到高。
     * <p>
     * Web 端传 {@code [全局 mcp.json, 项目 mcp.json]}：先读全局，再用项目覆盖同名 server。
     * CLI 只传一个，行为和以前完全一样。
     */
    private final List<Path> configPaths;
    private final McpSamplingHandler sampling;
    private final Map<String, ServerState> servers = new LinkedHashMap<>();
    private final Map<ToolRegistry, Set<String>> attached =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicInteger notificationCount = new AtomicInteger();
    private boolean configFound;

    private McpManager(List<Path> configPaths, McpSamplingHandler sampling) {
        this.configPaths = configPaths == null
                ? List.of()
                : configPaths.stream()
                        .filter(path -> path != null)
                        .map(path -> path.toAbsolutePath().normalize())
                        .toList();
        this.sampling = sampling;
    }

    /** 不带 sampling 的版本：server 发 sampling 请求会被拒绝。 */
    public static McpManager load(Path configPath) {
        return load(configPath, null);
    }

    /** 读配置并连接。配置文件不存在时返回一个空管理器，不报错。 */
    public static McpManager load(Path configPath, McpSamplingHandler sampling) {
        return loadAll(configPath == null ? List.of() : List.of(configPath), sampling);
    }

    /** 多配置文件：按顺序读，后面的覆盖前面的同名 server。 */
    public static McpManager loadAll(List<Path> configPaths, McpSamplingHandler sampling) {
        McpManager manager = new McpManager(configPaths, sampling);
        manager.readConfig();
        manager.connectAll();
        return manager;
    }

    /** 主配置文件（项目优先，没有就是全局）。UI 展示用。 */
    public Path configPath() {
        return configPaths.isEmpty() ? null : configPaths.get(configPaths.size() - 1);
    }

    /** 全部配置文件，按优先级从低到高。 */
    public List<Path> configPaths() {
        return configPaths;
    }

    public boolean configured() {
        return configFound;
    }

    public int notificationCount() {
        return notificationCount.get();
    }

    /** 把当前所有 MCP 工具注册进一个 ToolRegistry（Web 每个会话一份）。 */
    public synchronized void attach(ToolRegistry registry) {
        if (registry == null) {
            return;
        }
        Set<String> names = attached.computeIfAbsent(registry, key -> new LinkedHashSet<>());
        for (ServerState state : servers.values()) {
            registerState(registry, state, names);
        }
    }

    /** 所有 server 当前暴露的工具快照，给子代理按需注入。 */
    public synchronized List<Tool> tools() {
        List<Tool> tools = new ArrayList<>();
        for (ServerState state : servers.values()) {
            tools.addAll(buildTools(state));
        }
        return tools;
    }

    /** 当前所有对外暴露的 MCP 工具名，给 /api/config 的 tools 列表用。 */
    public synchronized List<String> toolNames() {
        List<String> names = new ArrayList<>();
        for (Tool tool : tools()) {
            names.add(tool.name());
        }
        return names;
    }

    /** Web / CLI 的状态快照。注意：不包含 env / headers，避免把密钥带出去。 */
    public synchronized Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", configFound);
        out.put("configPath", configPath() == null ? "" : configPath().toString());
        out.put("configPaths", configPaths.stream().map(Path::toString).toList());
        out.put("notificationCount", notificationCount.get());
        List<Map<String, Object>> list = new ArrayList<>();
        for (ServerState state : servers.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", state.config.name());
            item.put("transport", state.config.isHttp() ? "http" : "stdio");
            item.put("source", state.source);
            item.put("scope", state.global ? "global" : "project");
            item.put("toolLoading", state.config.toolLoading());
            item.put("sampling", state.config.sampling());
            item.put("oauth", state.config.oauth() != null);
            item.put("connected", state.connected);
            item.put("error", state.error == null ? "" : state.error);
            List<String> tools = new ArrayList<>();
            for (McpClient.ToolInfo tool : state.tools) {
                tools.add(tool.name());
            }
            item.put("tools", tools);
            item.put("resources", state.resources.size());
            item.put("prompts", state.prompts.size());
            list.add(item);
        }
        out.put("servers", list);
        return out;
    }

    @Override
    public synchronized void close() {
        for (ServerState state : servers.values()) {
            if (state.client != null) {
                state.client.close();
                state.client = null;
            }
            state.connected = false;
        }
        attached.clear();
    }

    /**
     * 重读 {@code mcp.json} 并重连所有 server。
     * <p>
     * 用户改完配置不想重启进程时走这条路（Web 端 {@code POST /api/mcp/reload}）。
     * 顺序很重要：<b>先关旧 client，再清状态，最后重读</b>——
     * 反过来的话，{@link #readConfig()} 会往还挂着旧连接的 map 里塞新条目，
     * 子进程就漏了。
     * <p>
     * <b>attach 过的注册表会失效</b>：旧工具对象绑的是已经关掉的 client，
     * 再调只会报"连接已关闭"。这里不清 attached（那是弱引用，让它们自然回收），
     * 但把工具摘干净，避免注册表里留着一堆死工具。调用方（{@code WebServer}）
     * 负责丢掉缓存的 runtime，重建时 {@link #attach(ToolRegistry)} 会重新投影。
     * <p>
     * 配置坏掉不抛异常：{@link #readConfig()} 只打日志，最坏情况是零个 server——
     * 相当于"这个项目暂时没有 MCP"，本地工具照常工作。
     */
    public synchronized void reload() {
        // 1. 关掉现有连接（可能是子进程，必须显式 close）
        for (ServerState state : servers.values()) {
            if (state.client != null) {
                try {
                    state.client.close();
                } catch (RuntimeException e) {
                    System.err.println("[mcp] 关闭 " + state.config.name() + " 失败：" + e.getMessage());
                }
                state.client = null;
            }
            state.connected = false;
        }
        // 2. 把旧工具从挂过的注册表里摘掉，免得它们继续被模型看到
        detachAll();
        servers.clear();
        configFound = false;
        notificationCount.set(0);
        // 3. 重新读配置、重新连
        readConfig();
        connectAll();
    }

    /** 从所有挂过的注册表里摘掉 MCP 工具；注册表本身留着（本地工具还要用）。 */
    private void detachAll() {
        synchronized (attached) {
            for (Map.Entry<ToolRegistry, Set<String>> entry : attached.entrySet()) {
                ToolRegistry registry = entry.getKey();
                if (registry == null) {
                    continue;
                }
                for (String name : entry.getValue()) {
                    registry.remove(name);
                }
                entry.getValue().clear();
            }
        }
    }

    // ============================================================
    // 配置
    // ============================================================

    private void readConfig() {
        for (Path configPath : configPaths) {
            readConfig(configPath);
        }
    }

    /**
     * 读一个配置文件并合并进 {@link #servers}。
     * <p>
     * 同名 server 后读到的直接覆盖先读到的——这就是\"项目覆盖全局\"的实现。
     * 覆盖只换配置对象，旧 client 由 {@link #reload()} 负责关；
     * 首次 load 时还没有 client，直接 put 即可。
     */
    private void readConfig(Path configPath) {
        if (configPath == null || !Files.exists(configPath)) {
            return;
        }
        configFound = true;
        try {
            JsonNode root = MAPPER.readTree(Files.readString(configPath, StandardCharsets.UTF_8));
            JsonNode serverNode = root.path("mcpServers");
            if (!serverNode.isObject()) {
                System.err.println("[mcp] " + configPath + " 缺少 mcpServers 对象，忽略");
                return;
            }
            Iterator<Map.Entry<String, JsonNode>> fields = serverNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                try {
                    McpServerConfig config = parse(entry.getKey(), entry.getValue());
                    if (config.enabled()) {
                        ServerState state = new ServerState(config);
                        // 记下来源：UI 要区分"全局配的"和"这个项目配的"
                        state.source = configPath.toString();
                        state.global = !configPath.equals(configPaths.get(configPaths.size() - 1));
                        servers.put(config.name(), state);
                    } else {
                        // 禁用也是一种覆盖：全局开了某个 server，项目可以显式关掉它
                        servers.remove(config.name());
                        System.err.println("[mcp] " + config.name() + " 已禁用，跳过");
                    }
                } catch (Exception e) {
                    System.err.println("[mcp] 配置 " + entry.getKey() + " 无效：" + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("[mcp] 读配置失败：" + configPath + "：" + e.getMessage());
        }
    }

    private McpServerConfig parse(String name, JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("配置项不是对象");
        }
        String url = expand(text(node, "url"));
        String command = expand(text(node, "command"));
        String transport = expand(text(node, "transport"));
        if (transport.isBlank()) {
            transport = expand(text(node, "type"));   // 兼容部分客户端把 transport 写成 type
        }
        if (transport.isBlank()) {
            transport = url.isBlank() ? "stdio" : "http";
        }
        List<String> args = new ArrayList<>();
        JsonNode argsNode = node.path("args");
        if (argsNode.isArray()) {
            for (JsonNode item : argsNode) {
                args.add(expand(item.asText()));
            }
        }
        Map<String, String> env = object(node.path("env"));
        Map<String, String> headers = object(node.path("headers"));
        String cwd = expand(text(node, "cwd"));
        Path workingDir = cwd.isBlank() ? null : Path.of(cwd);
        String risk = expand(text(node, "risk"));
        boolean enabled = !node.has("enabled") || node.path("enabled").asBoolean(true);
        String toolLoading = expand(text(node, "toolLoading"));
        if (toolLoading.isBlank()) {
            toolLoading = "eager";
        }
        boolean sampling = node.path("sampling").asBoolean(false);
        OAuthConfig oauth = parseOAuth(node.path("oauth"));

        if ("http".equalsIgnoreCase(transport) || "streamable-http".equalsIgnoreCase(transport)) {
            if (url.isBlank()) {
                throw new IllegalArgumentException("HTTP 模式必须配 url");
            }
        } else if (command.isBlank()) {
            throw new IllegalArgumentException("stdio 模式必须配 command");
        }
        return new McpServerConfig(name, transport, command, args, env, url, headers,
                workingDir, risk, enabled, toolLoading, sampling, oauth);
    }

    private OAuthConfig parseOAuth(JsonNode node) {
        if (node == null || !node.isObject() || node.isEmpty()) {
            return null;
        }
        String authorizationUrl = expand(text(node, "authorizationUrl"));
        String grant = expand(text(node, "grant"));
        if (grant.isBlank()) {
            grant = authorizationUrl.isBlank() ? "client_credentials" : "authorization_code";
        }
        List<String> scopes = new ArrayList<>();
        JsonNode scopeNode = node.path("scopes");
        if (scopeNode.isArray()) {
            for (JsonNode item : scopeNode) {
                scopes.add(expand(item.asText()));
            }
        } else {
            String scope = expand(text(node, "scope"));
            if (!scope.isBlank()) {
                scopes.addAll(Arrays.asList(scope.trim().split("\\s+")));
            }
        }
        boolean cache = !node.has("cacheTokens") || node.path("cacheTokens").asBoolean(true);
        return new OAuthConfig(
                grant,
                authorizationUrl,
                expand(text(node, "tokenUrl")),
                expand(text(node, "clientId")),
                expand(text(node, "clientSecret")),
                scopes,
                expand(text(node, "redirectUri")),
                expand(text(node, "audience")),
                expand(text(node, "tokenAuth")),
                expand(text(node, "accessToken")),
                expand(text(node, "refreshToken")),
                cache,
                expand(text(node, "resource"))
        );
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    private static Map<String, String> object(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                out.put(entry.getKey(), expand(entry.getValue().asText("")));
            }
        }
        return out;
    }

    /** ${VAR} 从环境变量展开，配置文件里就不用写密钥明文。 */
    private static String expand(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        Matcher matcher = ENV.matcher(value);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String replacement = System.getenv(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(
                    replacement == null ? matcher.group() : replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    // ============================================================
    // 连接与刷新
    // ============================================================

    private void connectAll() {
        for (ServerState state : servers.values()) {
            connectServer(state);
        }
    }

    private void connectServer(ServerState state) {
        try {
            OAuthTokenProvider oauth = state.config.oauth() == null
                    ? null
                    : new OAuthTokenProvider(state.config.name(), state.config.oauth(),
                    state.config.url());
            state.client = McpClient.connect(state.config, oauth, sampling);
            state.client.onNotification(message -> {
                String method = String.valueOf(message.get("method"));
                if (method != null && method.endsWith("list_changed")) {
                    notificationCount.incrementAndGet();
                    System.err.println("[mcp] " + state.config.name() + " 通知：" + method + "，刷新工具列表");
                    refreshServer(state);
                }
            });
            refreshServer(state);
            state.connected = true;
            state.error = "";
            System.err.println("[mcp] " + state.config.name() + " 已连接（"
                    + state.tools.size() + " 个工具）");
        } catch (Exception e) {
            state.connected = false;
            state.error = friendly(e);
            System.err.println("[mcp] " + state.config.name() + " 连接失败：" + state.error);
        }
    }

    /** 重新拉工具/资源/提示词，并刷新所有 attach 过的注册表。 */
    private synchronized void refreshServer(ServerState state) {
        if (state.client == null) {
            return;
        }
        try {
            state.tools = state.client.listTools();
            state.connected = true;
            state.error = "";
        } catch (Exception e) {
            state.connected = false;
            state.error = friendly(e);
            System.err.println("[mcp] " + state.config.name() + " 拉工具列表失败：" + state.error);
            return;
        }
        Map<String, Object> capabilities = state.client.capabilities();
        if (capabilities.containsKey("resources")) {
            try {
                state.resources = state.client.listResources();
            } catch (Exception e) {
                state.resources = List.of();
                System.err.println("[mcp] " + state.config.name() + " 拉资源列表失败：" + friendly(e));
            }
        }
        if (capabilities.containsKey("prompts")) {
            try {
                state.prompts = state.client.listPrompts();
            } catch (Exception e) {
                state.prompts = List.of();
                System.err.println("[mcp] " + state.config.name() + " 拉提示词列表失败：" + friendly(e));
            }
        }
        refreshAttached();
    }

    private void refreshAttached() {
        synchronized (attached) {
            for (Map.Entry<ToolRegistry, Set<String>> entry : attached.entrySet()) {
                ToolRegistry registry = entry.getKey();
                if (registry == null) {
                    continue;
                }
                for (String name : entry.getValue()) {
                    registry.remove(name);
                }
                entry.getValue().clear();
                for (ServerState state : servers.values()) {
                    registerState(registry, state, entry.getValue());
                }
            }
        }
    }

    private void registerState(ToolRegistry registry, ServerState state, Set<String> names) {
        if (!state.connected || state.client == null) {
            return;
        }
        for (Tool tool : buildTools(state)) {
            registry.register(tool);
            names.add(tool.name());
        }
    }

    /** 一个 server 当前应暴露的全部工具：远端工具 + resources/prompts 元工具。 */
    private List<Tool> buildTools(ServerState state) {
        List<Tool> tools = new ArrayList<>();
        if (!state.connected || state.client == null) {
            return tools;
        }
        String server = state.config.name();
        Risk risk = state.config.riskLevel();

        if (state.config.lazyTools()) {
            // 工具太多时不要把所有 schema 都塞进 tools 数组——
            // 只暴露三个元工具，模型先看清单、再按需读 schema、最后调用。
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "list_tools"),
                    "[MCP:" + server + "] 列出这个 server 的工具（名称 + 一句话描述）。"
                            + "工具很多时先用它筛选，再 describe_tool 看参数。",
                    Schema.object().build(),
                    Risk.LOW,
                    args -> formatToolList(state.tools)
            ));
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "describe_tool"),
                    "[MCP:" + server + "] 查看一个工具的完整参数 schema。调用 call_tool 前先看这个。",
                    Schema.object().string("name", "工具名，从 list_tools 获取", true).build(),
                    Risk.LOW,
                    args -> describeTool(state.tools, Args.require(args, "name"))
            ));
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "call_tool"),
                    "[MCP:" + server + "] 调用一个工具。arguments 必须符合 describe_tool 返回的 schema。",
                    Schema.object()
                            .string("name", "工具名", true)
                            .raw("arguments", Map.of(
                                    "type", "object",
                                    "description", "工具参数，键值对",
                                    "additionalProperties", true
                            ), false)
                            .build(),
                    risk,
                    args -> state.client.callTool(
                            Args.require(args, "name"),
                            asMap(args.get("arguments")))
            ));
        } else {
            for (McpClient.ToolInfo info : state.tools) {
                tools.add(new McpTool(server, state.client, info, risk));
            }
        }

        Map<String, Object> capabilities = state.client.capabilities();
        if (capabilities.containsKey("resources")) {
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "list_resources"),
                    "[MCP:" + server + "] 列出这个 server 提供的资源（URI、名称、类型）",
                    Schema.object().build(),
                    Risk.LOW,
                    args -> formatResources(state.client.listResources())
            ));
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "read_resource"),
                    "[MCP:" + server + "] 按 URI 读取一个资源的内容",
                    Schema.object().string("uri", "资源 URI，从 list_resources 获取", true).build(),
                    Risk.LOW,
                    args -> state.client.readResource(Args.require(args, "uri"))
            ));
        }
        if (capabilities.containsKey("prompts")) {
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "list_prompts"),
                    "[MCP:" + server + "] 列出这个 server 提供的提示词模板",
                    Schema.object().build(),
                    Risk.LOW,
                    args -> formatPrompts(state.client.listPrompts())
            ));
            tools.add(new McpMetaTool(
                    McpNames.exposed(server, "get_prompt"),
                    "[MCP:" + server + "] 获取一个提示词模板的内容，arguments 是字符串键值对",
                    Schema.object()
                            .string("name", "提示词名称，从 list_prompts 获取", true)
                            .raw("arguments", Map.of(
                                    "type", "object",
                                    "description", "提示词参数，键值都是字符串",
                                    "additionalProperties", Map.of("type", "string")
                            ), false)
                            .build(),
                    Risk.LOW,
                    args -> state.client.getPrompt(
                            Args.require(args, "name"),
                            asMap(args.get("arguments")))
            ));
        }
        return tools;
    }

    private static String formatToolList(List<McpClient.ToolInfo> tools) {
        if (tools.isEmpty()) {
            return "（没有工具）";
        }
        StringBuilder out = new StringBuilder("工具（" + tools.size() + "）：\n");
        for (McpClient.ToolInfo tool : tools) {
            out.append("- ").append(tool.name());
            String description = tool.description();
            if (description != null && !description.isBlank()) {
                String first = description.lines().findFirst().orElse("").strip();
                out.append("：").append(first.length() > 120
                        ? first.substring(0, 120) + "…" : first);
            }
            out.append('\n');
        }
        return out.toString().strip();
    }

    private static String describeTool(List<McpClient.ToolInfo> tools, String name) {
        for (McpClient.ToolInfo tool : tools) {
            if (tool.name().equals(name)) {
                try {
                    return "工具：" + tool.name()
                            + "\n描述：" + (tool.description() == null ? "" : tool.description())
                            + "\n参数 schema：\n" + MAPPER.writerWithDefaultPrettyPrinter()
                            .writeValueAsString(tool.inputSchema());
                } catch (Exception e) {
                    throw new IllegalArgumentException("序列化工具 schema 失败：" + e.getMessage());
                }
            }
        }
        throw new IllegalArgumentException("工具不存在：" + name + "（先用 list_tools 看清单）");
    }

    private static String formatResources(List<McpClient.ResourceInfo> resources) {
        if (resources.isEmpty()) {
            return "（没有资源）";
        }
        StringBuilder out = new StringBuilder("资源（" + resources.size() + "）：\n");
        for (McpClient.ResourceInfo resource : resources) {
            out.append("- ").append(resource.uri());
            if (resource.name() != null && !resource.name().isBlank()) {
                out.append(" · ").append(resource.name());
            }
            if (resource.mimeType() != null && !resource.mimeType().isBlank()) {
                out.append(" [").append(resource.mimeType()).append(']');
            }
            if (resource.description() != null && !resource.description().isBlank()) {
                out.append("：").append(resource.description());
            }
            out.append('\n');
        }
        return out.toString().strip();
    }

    private static String formatPrompts(List<McpClient.PromptInfo> prompts) {
        if (prompts.isEmpty()) {
            return "（没有提示词）";
        }
        StringBuilder out = new StringBuilder("提示词（" + prompts.size() + "）：\n");
        for (McpClient.PromptInfo prompt : prompts) {
            out.append("- ").append(prompt.name());
            if (prompt.description() != null && !prompt.description().isBlank()) {
                out.append("：").append(prompt.description());
            }
            if (!prompt.arguments().isEmpty()) {
                out.append("  参数：").append(String.join("、", prompt.arguments()));
            }
            out.append('\n');
        }
        return out.toString().strip();
    }

    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> out = new LinkedHashMap<>();
            source.forEach((key, item) -> out.put(String.valueOf(key), item));
            return out;
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                JsonNode node = MAPPER.readTree(text);
                if (node.isObject()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
                    while (fields.hasNext()) {
                        Map.Entry<String, JsonNode> entry = fields.next();
                        out.put(entry.getKey(), entry.getValue().asText(""));
                    }
                    return out;
                }
            } catch (Exception ignored) {
                // 参数不是 JSON，就当没有
            }
        }
        return Map.of();
    }

    private static String friendly(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /** 一个 server 的运行时状态。 */
    private static final class ServerState {
        final McpServerConfig config;
        McpClient client;
        List<McpClient.ToolInfo> tools = List.of();
        List<McpClient.ResourceInfo> resources = List.of();
        List<McpClient.PromptInfo> prompts = List.of();
        boolean connected;
        String error = "";

        /** 这个 server 是从哪个配置文件读出来的，UI 展示来源用。 */
        String source = "";

        /** 是否来自全局配置（{@code ~/.pureharness/mcp.json}）而不是项目配置。 */
        boolean global;

        ServerState(McpServerConfig config) {
            this.config = config;
        }
    }
}
