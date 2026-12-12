package cn.codez.pureharness.web;

import cn.codez.pureharness.core.ApprovalMode;
import cn.codez.pureharness.core.Approver;
import cn.codez.pureharness.core.Project;
import cn.codez.pureharness.core.ProjectMemory;
import cn.codez.pureharness.core.ProjectStore;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.TodoItem;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.skills.Skill;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ModelConfig;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * pureharness Web 适配层：JDK 自带 HttpServer + SSE + 静态资源。
 * <p>
 * 路由很小，刻意不引入 Spring：
 * <pre>
 * GET  /api/config
 * GET  /api/projects                         → 项目列表 + 当前项目
 * POST /api/projects                         → 新建项目（body {"name","rootPath"}）
 * POST /api/projects/{id}/open               → 切换当前项目
 * GET  /api/skills                           → 当前项目的技能清单
 * POST /api/skills/reload                    → 重扫技能目录，丢掉缓存的会话运行时
 * GET  /api/memory                           → AGENTS.md 内容（32KB 截断）
 * POST /api/mcp/reload                       → 重读 mcp.json 并重连
 * GET  /api/workspace                        → 侧边栏项目空间树（项目分组 + 无项目对话）
 * GET  /api/sessions                         → 只列当前项目的会话
 * POST /api/sessions                         → 新建会话（body 可选 {"projectId"}）
 * GET  /api/sessions/{id}
 * DELETE /api/sessions/{id}
 * POST /api/sessions/{id}/rename            → 重命名（body {"title":"新标题"}）
 * POST /api/sessions/{id}/pin               → 置顶 / 取消置顶（body {"pinned":true|false}）
 * GET  /api/sessions/{id}/export            → 导出（?format=markdown|json，默认 markdown）
 * GET  /api/sessions/{id}/todos             → 计划清单
 * GET  /api/sessions/{id}/usage             → 该会话的 token 用量
 * POST /api/sessions/{id}/messages          → text/event-stream
 * GET  /api/usage                            → 当前项目所有会话的用量汇总
 * POST /api/runs/{runId}/approvals/{id}     → 审批决定
 * POST /api/runs/{runId}/cancel
 * POST /api/mode
 * GET  /                                     → src/main/resources/web/index.html
 * </pre>
 */
public final class WebServer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<String> TOOL_NAMES = List.of(
            "get_time", "calculator", "fs_read", "fs_glob", "fs_grep",
            "fs_write", "fs_edit", "web_fetch", "run_command", "subagent", "todo",
            "skills_list", "skill_view", "skill_read"
    );

    /**
     * 请求体里表示"不要项目，我要一条通用对话"的魔法串。
     * <p>
     * 前端点"新对话"时传它，比传 JSON {@code null} 更不容易在序列化层被丢掉
     * （很多前端库会把 undefined 字段直接省略，那就变成"没给"= 跟随当前项目了）。
     * 服务端两种写法都认。
     */
    private static final String GENERAL_PROJECT = "general";

    private final HttpServer server;
    private final ChatModel model;
    private final SessionStore store;

    /**
     * 项目仓库。会话按项目隔离，所以它是"当前项目是谁"的唯一真源。
     * <p>
     * 用构造器注入的 store 时，测试能把 {@code projects.json} 写进临时目录。
     */
    private final ProjectStore projects;

    /**
     * 项目上下文缓存：{@code projectId → Workspace/Mcp/Skills}。
     * <p>
     * 按需创建（第一次访问某个项目时才 load MCP），但**不随切换销毁**——
     * 用户在两三个项目间来回切是常态，每次都重连 MCP 太贵。
     * 关服时统一在 {@link #stop()} 里收。
     */
    private final Map<String, ProjectContext> contexts = new ConcurrentHashMap<>();

    /**
     * 全局配置目录，所有项目共享的那一层。
     * <p>
     * 默认 {@code ~/.pureharness}：里面有 {@code skills/} 和 {@code mcp.json}，
     * 每个项目都能用，项目根目录下的同名内容可以覆盖它。
     * 自检把它指到临时目录，避免读到开发机上真实的全局技能。
     */
    private final Path globalRoot;

    private final WebApprover approver = new WebApprover();

    private final Map<String, SessionRuntime> runtimes = new ConcurrentHashMap<>();
    private final Map<String, RunContext> runs = new ConcurrentHashMap<>();

    private volatile ApprovalMode mode = ApprovalMode.CONFIRM_CHANGES;

    /** 压缩阈值（token 数）。Web 端“自动压缩”下拉可调，运行时对所有会话生效。 */
    private volatile int compactThreshold = loadCompactThreshold();

    private static final java.util.prefs.Preferences PREFS =
            java.util.prefs.Preferences.userNodeForPackage(WebServer.class);

    /** 上次在 Web 端选过的压缩百分比；没有就按模型窗口的默认策略。 */
    private static int loadCompactThreshold() {
        int percent = PREFS.getInt("compactThresholdPercent", -1);
        if (percent >= 20 && percent <= 95) {
            return Math.max(32000, (int) (ModelConfig.contextWindow() * percent / 100.0));
        }
        return ModelConfig.compactThreshold();
    }

    /**
     * 单项目启动方式（保持旧签名）：把启动目录注册成默认项目。
     * <p>
     * {@code projects.json} 用默认位置 {@code ~/.pureharness/projects.json}——
     * 项目列表是"这台机器上有哪些项目"，本来就该跨启动目录共享，
     * 跟着 {@code sessions} 目录走会让换个启动目录就看不到自己的项目。
     */
    public WebServer(int port, ChatModel model, SessionStore store, Workspace workspace) throws IOException {
        this(port, model, store, workspace, new ProjectStore());
    }

    /**
     * 显式注入 {@link ProjectStore} 的版本，自检用它把项目表写进临时目录。
     *
     * @param initialWorkspace 启动目录，会被 {@link ProjectStore#ensureDefault} 注册成默认项目
     * @param projects         项目仓库；还没 {@code ensureDefault} 过也行
     */
    public WebServer(int port, ChatModel model, SessionStore store, Workspace initialWorkspace,
                     ProjectStore projects) throws IOException {
        this(port, model, store, initialWorkspace, projects, null);
    }

    /**
     * 全参数版本：额外指定全局配置目录。
     *
     * @param globalRoot 全局 {@code skills/} 与 {@code mcp.json} 所在目录；
     *                   {@code null} 用 {@code ~/.pureharness}。自检传临时目录，
     *                   免得把开发机上真实的全局技能读进断言
     */
    public WebServer(int port, ChatModel model, SessionStore store, Workspace initialWorkspace,
                     ProjectStore projects, Path globalRoot) throws IOException {
        if (initialWorkspace == null) {
            throw new IllegalArgumentException("initialWorkspace 不能为空");
        }
        this.model = model;
        this.store = store;
        this.projects = projects == null ? new ProjectStore() : projects;
        this.globalRoot = globalRoot == null ? null : globalRoot.toAbsolutePath().normalize();
        // 没有项目就先补默认项目：后面所有路由都假设 activeProjectId 是有效的
        this.projects.ensureDefault(initialWorkspace.root());
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        this.server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "pureharness-web");
            thread.setDaemon(true);
            return thread;
        }));
        this.server.createContext("/api/", this::handleApi);
        this.server.createContext("/", this::handleStatic);
    }

    public void start() {
        server.start();
    }

    public void stop() {
        // 每个项目上下文都挂着自己的 MCP 连接（可能是子进程），逐个收掉
        for (ProjectContext context : contexts.values()) {
            try {
                context.close();
            } catch (RuntimeException e) {
                System.err.println("[web] 关闭项目上下文失败 " + context.projectId()
                        + "：" + e.getMessage());
            }
        }
        contexts.clear();
        server.stop(0);
    }

    public int port() {
        return server.getAddress().getPort();
    }

    // ===== API =====

    private void handleApi(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        String path = exchange.getRequestURI().getPath();
        try {
            if ("/api/config".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, config());
                return;
            }
            if ("/api/mcp".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, activeContext().mcp().status());
                return;
            }
            if ("/api/mcp/reload".equals(path) && "POST".equals(method)) {
                ProjectContext context = activeContext();
                context.mcp().reload();
                // MCP 工具对象绑的是刚被关掉的 client，缓存的 runtime 必须重建，
                // 否则模型看到的还是那批"调一下就报连接已关闭"的死工具
                int evicted = evictRuntimes(context.projectId());
                Map<String, Object> payload = new LinkedHashMap<>(context.mcp().status());
                payload.put("reloaded", true);
                payload.put("evictedRuntimes", evicted);
                sendJson(exchange, 200, payload);
                return;
            }
            if ("/api/skills".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, skillsPayload(activeContext(), false, 0));
                return;
            }
            if ("/api/skills/reload".equals(path) && "POST".equals(method)) {
                ProjectContext context = activeContext();
                // 全局技能是所有项目共享的：只刷当前项目会让别的项目继续用旧清单
                for (ProjectContext each : contexts.values()) {
                    each.skills().reload();
                }
                // 新技能的工具体和 L1 清单都进了 system，老 runtime 里两样都是旧的
                int evicted = evictRuntimes(context.projectId());
                sendJson(exchange, 200, skillsPayload(context, true, evicted));
                return;
            }
            if ("/api/memory".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, memoryPayload(activeContext()));
                return;
            }
            if ("/api/usage".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, projectUsage(projects.activeProjectId()));
                return;
            }
            if ("/api/projects".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, projectsPayload());
                return;
            }
            if ("/api/projects".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = readJson(exchange);
                String name = string(body.get("name"));
                String rootPath = string(body.get("rootPath"));
                if (name == null || name.isBlank()) {
                    sendError(exchange, 400, "项目名称不能为空");
                    return;
                }
                if (rootPath == null || rootPath.isBlank()) {
                    sendError(exchange, 400, "项目根目录不能为空");
                    return;
                }
                // 新建即切换：用户刚建完项目，下一步一定是想在里面干活。
                // 上下文不在这一刻建——下一次请求用到它时按需创建，免得建项目被 MCP 连接拖慢
                projects.create(name, Path.of(rootPath));
                sendJson(exchange, 200, projectsPayload());
                return;
            }
            if (path.startsWith("/api/projects/") && path.endsWith("/open") && "POST".equals(method)) {
                String id = decode(path.substring("/api/projects/".length(),
                        path.length() - "/open".length()));
                if (projects.get(id) == null) {
                    sendError(exchange, 404, "项目不存在：" + id);
                    return;
                }
                projects.open(id);
                sendJson(exchange, 200, config());
                return;
            }
            if ("/api/mode".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = readJson(exchange);
                ApprovalMode next = parseMode(String.valueOf(body.get("mode")));
                mode = next;
                runtimes.values().forEach(runtime -> runtime.setMode(next));
                sendJson(exchange, 200, config());
                return;
            }
            if ("/api/compact-threshold".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = readJson(exchange);
                int percent;
                try {
                    percent = Integer.parseInt(String.valueOf(body.get("percent")).strip());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("percent 必须是整数");
                }
                if (percent < 20 || percent > 95) {
                    throw new IllegalArgumentException("压缩阈值百分比要在 20-95 之间");
                }
                int window = ModelConfig.contextWindow();
                int next = Math.max(32000, (int) (window * percent / 100.0));
                compactThreshold = next;
                PREFS.putInt("compactThresholdPercent", percent);
                runtimes.values().forEach(runtime -> runtime.setCompactThreshold(next));
                sendJson(exchange, 200, config());
                return;
            }
            if ("/api/workspace".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, workspacePayload());
                return;
            }
            if ("/api/sessions".equals(path) && "GET".equals(method)) {
                // 只列当前项目的会话：切项目 = 换一套会话列表。
                // 侧边栏要"全都要"的时候走 /api/workspace，别改这里——CLI 和老前端都靠它
                String projectId = projects.activeProjectId();
                List<Map<String, Object>> items = new ArrayList<>();
                for (Session session : store.list(projectId)) {
                    items.add(summary(session));
                }
                sendJson(exchange, 200, items);
                return;
            }
            if ("/api/sessions".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = readJson(exchange);
                String requested = requestedProjectId(body);
                if (requested != null && projects.get(requested) == null) {
                    sendError(exchange, 400, "项目不存在：" + requested);
                    return;
                }
                Session session = store.newSession();
                // requested 为 null 就是"无项目会话"（通用对话）
                session.setProjectId(requested);
                // 无项目会话没有自己的项目上下文，但工具仍然需要一个 Workspace：
                // 沿用当前项目的技能 / 记忆 / 工作区，只是会话不归属它
                ProjectContext context = session.projectId() == null
                        ? activeContext()
                        : contextFor(session.projectId());
                session.history().add(Message.system(
                        WebPrompts.system(context.skills(), context.memory())));
                store.save(session);
                sendJson(exchange, 200, detail(session));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/context") && "GET".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(),
                        path.length() - "/context".length()));
                sendJson(exchange, 200, runtimeFor(id).contextReport().toMap());
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/todos") && "GET".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(),
                        path.length() - "/todos".length()));
                if (!store.exists(id)) {
                    sendError(exchange, 404, "会话不存在：" + id);
                    return;
                }
                sendJson(exchange, 200, todosPayload(store.load(id)));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/usage") && "GET".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(),
                        path.length() - "/usage".length()));
                if (!store.exists(id)) {
                    sendError(exchange, 404, "会话不存在：" + id);
                    return;
                }
                sendJson(exchange, 200, sessionUsage(store.load(id)));
                return;
            }
            if (path.startsWith("/api/sessions/") && "DELETE".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length()));
                SessionRuntime runtime = runtimes.get(id);
                if (runtime != null && runtime.running.get()) {
                    sendError(exchange, 409, "会话正在运行，等这次回答结束再删除");
                    return;
                }
                runtimes.remove(id);
                store.delete(id);
                sendJson(exchange, 200, Map.of("ok", true, "deleted", id));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/rename") && "POST".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(),
                        path.length() - "/rename".length()));
                Map<String, Object> body = readJson(exchange);
                Object rawTitle = body.get("title");
                String newTitle = rawTitle == null ? null : String.valueOf(rawTitle).strip();
                if (newTitle == null || newTitle.isEmpty()) {
                    sendError(exchange, 400, "标题不能为空");
                    return;
                }
                Session session = store.load(id);
                session.setTitle(newTitle);
                store.save(session);
                sendJson(exchange, 200, Map.of("ok", true, "id", id, "title", session.title()));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/pin") && "POST".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(),
                        path.length() - "/pin".length()));
                Map<String, Object> body = readJson(exchange);
                Boolean pinned = parseBoolean(body.get("pinned"));
                if (pinned == null) {
                    sendError(exchange, 400, "pinned 必须是布尔值");
                    return;
                }
                Session session = store.load(id);
                session.setPinned(pinned);
                store.save(session);
                sendJson(exchange, 200, Map.of("ok", true, "id", id, "pinned", pinned));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/export") && "GET".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(),
                        path.length() - "/export".length()));
                String format = queryParam(exchange.getRequestURI().getRawQuery(), "format");
                Session session = store.load(id);
                if ("json".equalsIgnoreCase(format)) {
                    byte[] bytes = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(detail(session));
                    sendDownload(exchange, "application/json; charset=utf-8", id + ".json", bytes);
                } else {
                    byte[] bytes = buildMarkdown(session).getBytes(StandardCharsets.UTF_8);
                    sendDownload(exchange, "text/markdown; charset=utf-8", id + ".md", bytes);
                }
                return;
            }
            if (path.startsWith("/api/sessions/") && !path.endsWith("/messages") && "GET".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length()));
                sendJson(exchange, 200, detail(store.load(id)));
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/compact") && "POST".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(), path.length() - "/compact".length()));
                SessionRuntime runtime = runtimeFor(id);
                if (runtime.running.get()) {
                    sendError(exchange, 409, "会话正在运行，等这次回答结束再压缩");
                    return;
                }
                sendJson(exchange, 200, runtime.compactNow());
                return;
            }
            if (path.startsWith("/api/sessions/") && path.endsWith("/messages") && "POST".equals(method)) {
                String id = decode(path.substring("/api/sessions/".length(), path.length() - "/messages".length()));
                handleMessage(exchange, id);
                return;
            }
            if (path.startsWith("/api/runs/") && path.contains("/approvals/") && "POST".equals(method)) {
                int marker = path.indexOf("/approvals/");
                String runId = decode(path.substring("/api/runs/".length(), marker));
                String approvalId = decode(path.substring(marker + "/approvals/".length()));
                Map<String, Object> body = readJson(exchange);
                Approver.Decision decision = parseDecision(String.valueOf(body.get("decision")));
                RunContext context = runs.get(runId);
                if (context == null) {
                    sendError(exchange, 404, "run 不存在或已结束");
                    return;
                }
                context.resolveApproval(approvalId, decision);
                sendJson(exchange, 200, Map.of("ok", true, "decision", decision.name().toLowerCase(Locale.ROOT)));
                return;
            }
            if (path.startsWith("/api/runs/") && path.endsWith("/cancel") && "POST".equals(method)) {
                String runId = decode(path.substring("/api/runs/".length(), path.length() - "/cancel".length()));
                RunContext context = runs.get(runId);
                if (context != null) {
                    context.cancel();
                }
                sendJson(exchange, 200, Map.of("ok", true));
                return;
            }
            sendError(exchange, 404, "未知接口：" + method + " " + path);
        } catch (IllegalArgumentException e) {
            sendError(exchange, 400, e.getMessage());
        } catch (RuntimeException e) {
            sendError(exchange, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            exchange.close();
        }
    }

    private void handleMessage(HttpExchange exchange, String sessionId) throws IOException {
        Map<String, Object> body = readJson(exchange);
        String content = String.valueOf(body.getOrDefault("content", "")).strip();
        if (content.isEmpty()) {
            sendError(exchange, 400, "content 不能为空");
            return;
        }

        SessionRuntime runtime = runtimeFor(sessionId);
        if (!runtime.running.compareAndSet(false, true)) {
            sendError(exchange, 409, "这个会话已经有一个 run 正在执行");
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);

        SseWriter sse = new SseWriter(exchange.getResponseBody());
        String runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        RunContext context = new RunContext(runId, runtime, sse);
        runs.put(runId, context);
        WebApprover.CURRENT.set(context);

        try {
            context.emit("run.start", Map.of(
                    "runId", runId,
                    "sessionId", sessionId,
                    "tokenEstimate", runtime.tokenEstimate(),
                    "model", model.modelName()
            ));

            runtime.refreshSystem();
            String answer = runtime.agent.run(content);

            // usage 是服务端返回的真值；tokenEstimate 是本地硬估。
            // 两个都发：前端优先显示真值，没有时回落到估算。
            Usage usage = runtime.agent.lastUsage();
            Map<String, Object> endPayload = new LinkedHashMap<>();
            endPayload.put("runId", runId);
            endPayload.put("content", answer == null ? "" : answer);
            endPayload.put("tokenEstimate", runtime.tokenEstimate());
            if (usage != null && usage.isPresent()) {
                endPayload.put("usage", Map.of(
                        "promptTokens", usage.promptTokens(),
                        "completionTokens", usage.completionTokens(),
                        "totalTokens", usage.totalTokens()));
            }
            context.emit("run.end", endPayload);
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            context.emit("error", Map.of("runId", runId, "message", message));
        } finally {
            runtime.running.set(false);
            try {
                runtime.save();
            } catch (RuntimeException e) {
                System.err.println("[web] 保存会话失败: " + e.getMessage());
            }
            runs.remove(runId);
            WebApprover.CURRENT.remove();
            sse.close();
        }
    }

    /**
     * 会话运行时。工具、技能、MCP 全部来自**该会话所属项目**的上下文——
     * 而不是"当前打开的项目"：会话跑起来之后用户又切了项目，
     * 这一轮也得继续待在它自己的项目里，否则路径和工具会突然换一套。
     */
    private SessionRuntime runtimeFor(String sessionId) {
        return runtimes.computeIfAbsent(sessionId, id -> {
            Session session = store.load(id);
            ProjectContext context = contextFor(session.projectId());
            return new SessionRuntime(session, new CancellableChatModel(model), context.workspace(), store,
                    approver, mode, context.mcp(), context.skills(), context.memory(), compactThreshold);
        });
    }

    /**
     * 丢掉某个项目下缓存的会话运行时，返回丢掉的数量。
     * <p>
     * 技能/MCP 热加载之后必须调一次：老的 {@link SessionRuntime} 里工具表是旧快照、
     * system 提示也是旧的。不丢的话用户点了"重新加载"却什么都没变，只能重启进程。
     * <p>
     * <b>正在跑的会话不丢</b>：它在用一个即将被 GC 的 runtime，硬删会把它正在写的
     * history 弄丢。留着它跑完——反正下一次 {@code runtimeFor} 会拿到新的。
     * <p>
     * 按 projectId 过滤而不是全清：其它项目的 runtime 和这次 reload 无关，
     * 清掉它们等于让用户切回去时白丢一次 system 提示。
     */
    private int evictRuntimes(String projectId) {
        String wanted = projectId == null || projectId.isBlank() ? Project.DEFAULT_ID : projectId;
        int evicted = 0;
        for (Map.Entry<String, SessionRuntime> entry : runtimes.entrySet()) {
            SessionRuntime runtime = entry.getValue();
            if (runtime == null || runtime.running.get()) {
                continue;
            }
            if (!wanted.equals(runtime.session.projectId())) {
                continue;
            }
            if (runtimes.remove(entry.getKey(), runtime)) {
                evicted++;
            }
        }
        return evicted;
    }

    /** 当前打开的项目上下文。 */
    private ProjectContext activeContext() {
        return contextFor(projects.activeProjectId());
    }

    /**
     * 取某个项目的上下文，没有就按需创建。
     * <p>
     * <b>回落到当前项目</b>：{@code projectId} 为 null 表示这条会话不属于任何项目
     * （通用对话）。它没有自己的 Workspace，但工具总得有个沙箱根、技能和记忆也得有来源，
     * 所以借用当前打开的那个项目——会话归属和"用谁的工作区"是两件事，
     * 前者由 session 记住，后者这一轮从 active 借。
     * <p>
     * id 找不到（项目被手改删了、老会话指向不存在的项目）时回落到默认项目：
     * 宁可让会话跑在默认工作区里，也不要抛异常把请求打死。
     */
    private ProjectContext contextFor(String projectId) {
        Project project = projectId == null || projectId.isBlank()
                ? projects.active()
                : projects.get(projectId);
        if (project == null) {
            project = projects.get(Project.DEFAULT_ID);
        }
        if (project == null) {
            throw new IllegalStateException("没有任何项目，ProjectStore.ensureDefault 没跑过？");
        }
        Project target = project;
        return contexts.computeIfAbsent(target.id(), id -> new ProjectContext(target, model, globalRoot));
    }

    // ===== DTO =====

    private Map<String, Object> config() {
        ProjectContext context = activeContext();
        Project project = context.project();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", model.modelName());
        out.put("modelDescription", ModelConfig.describe());
        out.put("mock", !ModelConfig.isConfigured());
        // workspace 保留：前端老字段用它显示当前工作区，语义正好等于"当前项目根目录"
        out.put("workspace", context.workspace().root().toString());
        out.put("projectId", project.id());
        out.put("projectName", project.name());
        out.put("projectRoot", project.rootPath().toString());
        out.put("approvalMode", switch (mode) {
            case CONFIRM_CHANGES -> "confirm";
            case AUTO -> "auto";
            case FULL_ACCESS -> "full";
        });
        out.put("compactThreshold", compactThreshold);
        out.put("compactKeepRecent", ModelConfig.compactKeepRecent());
        out.put("contextWindow", ModelConfig.contextWindow());
        List<String> tools = new ArrayList<>(TOOL_NAMES);
        tools.addAll(context.mcp().toolNames());
        out.put("tools", tools);
        out.put("skills", context.skills().list().stream().map(skill -> skill.name()).toList());
        return out;
    }

    /**
     * {@code GET /api/skills} 与 {@code POST /api/skills/reload} 的返回体。
     * <p>
     * 两个接口返回同一个形状，前端只写一次解析逻辑。{@code reloaded} 区分
     * "刚扫过盘"和"只是看看"——技能目录被删掉时，用户需要知道
     * 现在这份空清单是重新扫出来的，不是服务没响应。
     *
     * @param reloaded 这次是不是 reload 之后的状态
     * @param evicted  被丢掉的会话运行时数量；GET 时为 0
     */
    private Map<String, Object> skillsPayload(ProjectContext context, boolean reloaded, int evicted) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectId", context.projectId());
        List<String> roots = new ArrayList<>();
        for (Path root : context.skills().roots()) {
            roots.add(root.toString());
        }
        out.put("roots", roots);
        // 全局层：所有项目共享；面板用它告诉用户"技能放这儿，哪个项目都能用"
        out.put("globalRoot", (globalRoot == null ? ProjectContext.defaultGlobalRoot() : globalRoot)
                .resolve("skills").toString());
        out.put("rootPath", context.skills().root() == null
                ? context.workspace().root().resolve("skills").toString()
                : context.skills().root().toString());
        List<Map<String, Object>> skills = new ArrayList<>();
        for (Skill skill : context.skills().all()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", skill.name());
            item.put("description", skill.description());
            // triggers 永远给数组，不给 null：前端可以无脑 map
            item.put("triggers", skill.triggers() == null ? List.of() : skill.triggers());
            // 这个技能来自全局还是项目？UI 上区分一下，用户才知道改哪个文件
            item.put("scope", scopeOf(context, skill));
            skills.add(item);
        }
        out.put("skills", skills);
        if (reloaded) {
            out.put("reloaded", true);
            out.put("evictedRuntimes", evicted);
        }
        return out;
    }

    /**
     * 技能来自全局还是项目。
     * <p>
     * 交给 {@link SkillRegistry#scopeOf(Skill)} 判断，别在这里靠 {@code dir} 猜：
     * 扁平 {@code skills/x.md} 没有 {@code dir}，用路径判断会把它一律算成项目层。
     */
    private static String scopeOf(ProjectContext context, Skill skill) {
        return context.skills().scopeOf(skill);
    }

    /**
     * {@code GET /api/memory} 的返回体。
     * <p>
     * {@code content} 已经按 {@link ProjectMemory#MAX_CHARS} 截断过——
     * 这个接口是给面板预览用的，把几百 KB 的文件塞进浏览器对谁都没好处。
     * 文件不存在时 {@code path} 仍然给出预期位置，前端可以显示"点这里新建"。
     */
    private Map<String, Object> memoryPayload(ProjectContext context) {
        ProjectMemory memory = context.memory();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectId", context.projectId());
        out.put("path", memory.path().toString());
        out.put("exists", memory.exists());
        out.put("content", memory.content());
        out.put("updatedAt", memory.updatedAt());
        return out;
    }

    /** {@code GET /api/sessions/{id}/todos} 的返回体。 */
    private Map<String, Object> todosPayload(Session session) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", session.id());
        List<Map<String, Object>> items = new ArrayList<>();
        // 拷贝一份再遍历：TodoTool 可能正在同一个 list 上 clear()+addAll()
        for (TodoItem todo : List.copyOf(session.todos())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", todo.id());
            item.put("text", todo.text());
            item.put("status", todo.status().wireName());
            items.add(item);
        }
        out.put("todos", items);
        return out;
    }

    /** 单个会话的用量汇总，{@code GET /api/sessions/{id}/usage} 和项目汇总共用。 */
    private Map<String, Object> sessionUsage(Session session) {
        Usage total = Usage.ZERO;
        int messageCount = 0;
        for (Message message : session.history()) {
            if (Message.SYSTEM.equals(message.role())) {
                continue;
            }
            messageCount++;
            Usage usage = message.usage();
            if (usage != null && usage.isPresent()) {
                total = total.plus(usage);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", session.id());
        out.put("title", title(session));
        out.put("model", model.modelName());
        out.put("promptTokens", total.promptTokens());
        out.put("completionTokens", total.completionTokens());
        out.put("cachedTokens", total.cachedTokens());
        out.put("totalTokens", total.totalTokens());
        out.put("messageCount", messageCount);
        return out;
    }

    /**
     * {@code GET /api/usage}：当前项目所有会话的用量汇总。
     * <p>
     * 没有 usage 的会话也列出来（各字段补 0）：用户想看到的是"这个项目里聊过哪些会话"，
     * 只列有 usage 的会让列表看起来莫名少了几条。{@code totals} 是各会话之和，
     * 不重算 total（有些网关的 total 含缓存读写等额外计数）。
     * <p>
     * 列表项用 {@code id} 而不是单会话接口的 {@code sessionId}：这里一行就是一个会话，
     * 前端要拿它去拼 {@code /api/sessions/{id}/usage}，键名跟会话列表对齐最省事。
     */
    private Map<String, Object> projectUsage(String projectId) {
        Usage totals = Usage.ZERO;
        List<Map<String, Object>> sessions = new ArrayList<>();
        for (Session session : store.list(projectId)) {
            Map<String, Object> detail = sessionUsage(session);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", session.id());
            item.put("title", detail.get("title"));
            item.put("promptTokens", detail.get("promptTokens"));
            item.put("completionTokens", detail.get("completionTokens"));
            item.put("cachedTokens", detail.get("cachedTokens"));
            item.put("totalTokens", detail.get("totalTokens"));
            item.put("messageCount", detail.get("messageCount"));
            sessions.add(item);
            totals = totals.plus(new Usage(
                    asLong(item.get("promptTokens")),
                    asLong(item.get("completionTokens")),
                    asLong(item.get("totalTokens")),
                    asLong(item.get("cachedTokens"))));
        }
        Map<String, Object> totalsMap = new LinkedHashMap<>();
        totalsMap.put("promptTokens", totals.promptTokens());
        totalsMap.put("completionTokens", totals.completionTokens());
        totalsMap.put("cachedTokens", totals.cachedTokens());
        totalsMap.put("totalTokens", totals.totalTokens());
        totalsMap.put("sessionCount", sessions.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", model.modelName());
        out.put("totals", totalsMap);
        out.put("sessions", sessions);
        return out;
    }

    private static long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    /** {@code GET/POST /api/projects} 的返回体：当前项目 + 全部项目。 */
    private Map<String, Object> projectsPayload() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("activeProjectId", projects.activeProjectId());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Project project : projects.list()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", project.id());
            item.put("name", project.name());
            item.put("rootPath", project.rootPath().toString());
            item.put("createdAt", project.createdAt());
            item.put("lastOpenedAt", project.lastOpenedAt());
            items.add(item);
        }
        out.put("projects", items);
        return out;
    }

    /**
     * {@code GET /api/workspace} 的返回体：侧边栏那棵树。
     * <pre>
     * {
     *   "activeProjectId": "default",
     *   "projects": [{"id","name","rootPath","createdAt","lastOpenedAt","sessions":[...]}],
     *   "chats": [...]
     * }
     * </pre>
     * <p>
     * <b>为什么不复用 {@code /api/projects} + 逐项目拉 {@code /api/sessions}</b>：
     * 那是 N+1 次请求，而且每次请求之间用户可能切了项目，拼出来的树自相矛盾。
     * 一次算完，前端拿到的是同一瞬间的快照。
     * <p>
     * <b>排序</b>：项目按 {@code lastOpenedAt} 倒序（最近打开的在上面）；
     * 每个项目里的会话和 {@code chats} 都是 pinned 优先 + updatedAt 倒序，
     * 也就是 {@code store.list(...)} / {@code store.listAll()} 的既有顺序。
     * 这里刻意<b>不</b>沿用 {@code ProjectStore.list()} 的顺序——那个把 default 垫底，
     * 是"项目选择器"的语义；侧边栏要的是"最近在哪儿干活"。
     * <p>
     * {@code chats} 只放 {@code projectId} 为 null 的会话：它们不属于任何项目，
     * 所以不会出现在上面任何一个 {@code projects[].sessions} 里，两边不会重复。
     */
    private Map<String, Object> workspacePayload() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("activeProjectId", projects.activeProjectId());

        List<Project> ordered = new ArrayList<>(projects.list());
        ordered.sort(java.util.Comparator
                .comparingLong(Project::lastOpenedAt).reversed()
                .thenComparing(Project::id));

        List<Map<String, Object>> projectItems = new ArrayList<>(ordered.size());
        for (Project project : ordered) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", project.id());
            item.put("name", project.name());
            item.put("rootPath", project.rootPath().toString());
            item.put("createdAt", project.createdAt());
            item.put("lastOpenedAt", project.lastOpenedAt());
            List<Map<String, Object>> sessions = new ArrayList<>();
            for (Session session : store.list(project.id())) {
                sessions.add(summary(session));
            }
            item.put("sessions", sessions);
            projectItems.add(item);
        }
        out.put("projects", projectItems);

        List<Map<String, Object>> chats = new ArrayList<>();
        for (Session session : store.listAll()) {
            if (session.projectId() == null) {
                chats.add(summary(session));
            }
        }
        out.put("chats", chats);
        return out;
    }

    /**
     * 解析 {@code POST /api/sessions} 的 body，得出这个新会话该挂在哪个项目下。
     * <p>
     * 三态，和磁盘上的三态一一对应：
     * <ul>
     *   <li>body 里没有 {@code projectId} 字段（含空 body）→ 当前项目，保持老行为</li>
     *   <li>字段显式为 {@code null} 或 {@code "general"} → {@code null}，即无项目的通用对话</li>
     *   <li>字段是具体 id → 用它；存不存在由调用方校验并回 400</li>
     * </ul>
     *
     * @return 要写入会话的 projectId；{@code null} 表示无项目
     */
    private String requestedProjectId(Map<String, Object> body) {
        if (body == null || !body.containsKey("projectId")) {
            return projects.activeProjectId();
        }
        Object raw = body.get("projectId");
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).strip();
        if (text.isEmpty() || GENERAL_PROJECT.equalsIgnoreCase(text)) {
            return null;
        }
        return text;
    }

    private Map<String, Object> summary(Session session) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", session.id());
        out.put("title", title(session));
        // projectId 可以是 null（无项目的通用对话）。显式放进去而不是省掉这个键：
        // 前端要能区分"这条属于某项目"和"这条在对话区"，省掉键在 JS 里也是 undefined，
        // 但接口契约上"字段永远存在、值可能为 null"更好断言
        out.put("projectId", session.projectId());
        out.put("pinned", session.pinned());
        int messageCount = 0;
        for (Message message : session.history()) {
            if (!Message.SYSTEM.equals(message.role())) {
                messageCount++;
            }
        }
        out.put("messageCount", messageCount);
        out.put("createdAt", session.createdAt());
        out.put("updatedAt", session.updatedAt());
        out.put("tokenEstimate", cn.codez.pureharness.core.TokenEstimator.estimate(session.history()));
        return out;
    }

    private Map<String, Object> detail(Session session) {
        Map<String, Object> out = summary(session);
        List<Map<String, Object>> messages = new ArrayList<>();
        for (Message message : session.history()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.role());
            item.put("content", message.content());
            if (!message.toolCalls().isEmpty()) {
                List<Map<String, Object>> calls = new ArrayList<>();
                for (ToolCall call : message.toolCalls()) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("id", call.id());
                    entry.put("name", call.name());
                    entry.put("arguments", call.arguments());
                    calls.add(entry);
                }
                item.put("toolCalls", calls);
            }
            if (message.toolCallId() != null) {
                item.put("toolCallId", message.toolCallId());
            }
            // 历史会话也能看到"那次跑了多少"——usage 是存盘时单独补的，不是协议字段
            Usage stored = message.usage();
            if (stored != null && stored.isPresent()) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("promptTokens", stored.promptTokens());
                u.put("completionTokens", stored.completionTokens());
                u.put("totalTokens", stored.totalTokens());
                if (stored.cachedTokens() > 0) {
                    u.put("cachedTokens", stored.cachedTokens());
                }
                item.put("usage", u);
            }
            messages.add(item);
        }
        out.put("messages", messages);
        return out;
    }

    private String title(Session session) {
        // 用户手动起的名字优先；没命名才回落到自动摘要
        if (session.title() != null && !session.title().isBlank()) {
            return session.title();
        }
        for (Message message : session.history()) {
            if (Message.USER.equals(message.role()) && !message.content().isBlank()) {
                String text = message.content().replaceAll("\\s+", " ").strip();
                return text.length() > 32 ? text.substring(0, 32) + "…" : text;
            }
        }
        return "新会话";
    }

    /**
     * 把会话渲染成 Markdown：标题、创建时间、用户/助手消息、工具调用与工具结果摘要。
     * <p>
     * system 消息是内部提示词，不导给用户；工具结果单独成段，并附上它的 tool_call_id，
     * 便于和上面的工具调用对得上。
     */
    private String buildMarkdown(Session session) {
        StringBuilder md = new StringBuilder();
        md.append("# ").append(title(session)).append("\n\n");
        md.append("- 会话 ID：").append(session.id()).append('\n');
        md.append("- 创建时间：").append(Session.formatTime(session.createdAt())).append('\n');
        md.append("- 最后更新：").append(Session.formatTime(session.updatedAt())).append('\n');
        md.append("- 消息数：").append(session.history().stream()
                .filter(m -> !Message.SYSTEM.equals(m.role())).count()).append('\n');
        md.append("\n---\n\n");

        for (Message message : session.history()) {
            String role = message.role();
            if (Message.USER.equals(role)) {
                md.append("### 用户\n\n").append(message.content()).append("\n\n");
            } else if (Message.ASSISTANT.equals(role)) {
                if (!message.content().isBlank()) {
                    md.append("### 助手\n\n").append(message.content()).append("\n\n");
                }
                for (ToolCall call : message.toolCalls()) {
                    md.append("**工具调用**：`").append(call.name()).append("`\n\n");
                    md.append("参数：`").append(oneLine(call.arguments())).append("`\n\n");
                }
            } else if (Message.TOOL.equals(role)) {
                md.append("**工具结果**");
                if (message.toolCallId() != null) {
                    md.append("（").append(message.toolCallId()).append("）");
                }
                md.append("：\n\n").append(summarize(message.content())).append("\n\n");
            }
            // system 跳过
        }
        return md.toString();
    }

    /** 单行化：工具参数是 JSON 字符串，导出时压成一行更好读。 */
    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    /** 工具结果可能很长（整个文件内容），导出时截一段当摘要。 */
    private static String summarize(String text) {
        if (text == null) {
            return "";
        }
        String stripped = text.strip();
        return stripped.length() > 800 ? stripped.substring(0, 800) + "…" : stripped;
    }

    // ===== helpers =====

    private static ApprovalMode parseMode(String raw) {
        return switch (raw == null ? "" : raw.toLowerCase(Locale.ROOT)) {
            case "confirm", "confirm_changes", "确认" -> ApprovalMode.CONFIRM_CHANGES;
            case "auto", "自主" -> ApprovalMode.AUTO;
            case "full", "full_access", "完全" -> ApprovalMode.FULL_ACCESS;
            default -> throw new IllegalArgumentException("未知审批档位：" + raw);
        };
    }

    private static Approver.Decision parseDecision(String raw) {
        return switch (raw == null ? "" : raw.toLowerCase(Locale.ROOT)) {
            case "allow", "yes", "批准" -> Approver.Decision.ALLOW;
            case "always", "本次会话都批准" -> Approver.Decision.ALWAYS;
            case "deny", "no", "拒绝" -> Approver.Decision.DENY;
            default -> throw new IllegalArgumentException("未知审批决定：" + raw);
        };
    }

    private static Map<String, Object> readJson(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        if (bytes.length == 0) {
            return Map.of();
        }
        return MAPPER.readValue(bytes, new com.fasterxml.jackson.core.type.TypeReference<>() { });
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    /** 宽松取字符串：不是字符串或者没给都返回 null，交给调用方判空。 */
    private static String string(Object value) {
        return value instanceof String s ? s : null;
    }

    /** 宽松解析布尔：接受 true/false 布尔值，也接受 "true"/"false" 字符串。解析不了返回 null。 */
    private static Boolean parseBoolean(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).strip().toLowerCase(Locale.ROOT);
        if ("true".equals(text)) {
            return Boolean.TRUE;
        }
        if ("false".equals(text)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /** 从 query string 里取一个参数（已 URL 解码）；没有返回 null。 */
    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String name = eq >= 0 ? pair.substring(0, eq) : pair;
            if (name.equals(key)) {
                return decode(eq >= 0 ? pair.substring(eq + 1) : "");
            }
        }
        return null;
    }

    private static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, Map.of("error", message == null ? "unknown" : message));
    }

    /** 以附件形式下载：显式给 Content-Disposition，浏览器才会存文件而不是当页面渲染。 */
    private static void sendDownload(HttpExchange exchange, String contentType, String filename, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    // ===== static files =====

    private void handleStatic(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path == null || path.isBlank() || "/".equals(path)) {
            path = "/index.html";
        }
        if (path.contains("..")) {
            sendError(exchange, 400, "非法路径");
            exchange.close();
            return;
        }

        byte[] bytes = readResource("/web" + path);
        if (bytes == null && !path.contains(".")) {
            // SPA fallback：/ 之外的页面路径都交给前端
            bytes = readResource("/web/index.html");
        }
        if (bytes == null) {
            sendError(exchange, 404, "资源不存在：" + path);
            exchange.close();
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", contentType(path));
        exchange.getResponseHeaders().set("Cache-Control", path.contains("/assets/") ? "public, max-age=31536000, immutable" : "no-cache");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static byte[] readResource(String path) {
        try (InputStream in = WebServer.class.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            in.transferTo(out);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".json")) return "application/json; charset=utf-8";
        if (path.endsWith(".webmanifest")) return "application/manifest+json; charset=utf-8";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".woff2")) return "font/woff2";
        if (path.endsWith(".woff")) return "font/woff";
        return "application/octet-stream";
    }
}
