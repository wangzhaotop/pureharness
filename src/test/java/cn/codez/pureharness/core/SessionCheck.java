package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.MockChatModel;
import cn.codez.pureharness.llm.ToolCall;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 会话持久化 + 压缩兜底的验收。重点在四件事：
 * <ol>
 *   <li>存盘再读回来，tool_calls / tool_call_id 一条都不许丢</li>
 *   <li>{@code list()} / {@code latest()} 按修改时间排</li>
 *   <li><b>truncate 的切点不落在 tool 消息上</b>——落在上面就是 400</li>
 *   <li>摘要连续失败 3 次后，AgentLoop 会改走硬截断</li>
 * </ol>
 * <p>
 * 全程离线、不联网、不要 API Key；数据写临时目录，能反复跑，不碰 {@code ~/.pureharness}。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class SessionCheck {

    private static int passed;
    private static int failed;

    private SessionCheck() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println("SessionCheck —— 会话持久化 + 压缩兜底");

        Path temp = Files.createTempDirectory("pureharness-session-check");
        Path root = temp.resolve("sessions");
        System.out.println("临时目录：" + root);

        try {
            roundTrip(root);
            listing(root);
            titleAndPin(root);
            projectField(root);
            projectFilter(root);
            truncate();
            loopFallback();
        } finally {
            deleteTree(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ========== ① 存盘再读回来 ==========
    private static void roundTrip(Path root) {
        System.out.println();
        System.out.println("① 存盘再读回来，一条都不许丢");
        SessionStore store = new SessionStore(root);

        Session session = new Session("20200101-000000", 1_577_836_800_000L);
        session.history().add(Message.system("你是编程助手"));
        session.history().add(Message.user("src 下有多少行代码？"));
        session.history().add(Message.assistantToolCalls(List.of(
                new ToolCall("call_a", "run_command", "{\"command\":\"wc -l src/*.java\"}"))));
        session.history().add(Message.tool("call_a", "1417 total"));
        session.history().add(Message.assistant("一共 1417 行。")
                .withUsage(new cn.codez.pureharness.llm.Usage(2794, 85, 2879)));

        store.save(session);
        check("文件落到了 <id>.json", Files.isRegularFile(root.resolve("20200101-000000.json")));

        Session loaded = store.load(session.id());
        System.out.println("   存 " + session.history().size() + " 条 / 读回 "
                + loaded.history().size() + " 条");
        check("条数一致", loaded.history().size() == session.history().size());
        check("id 一致", session.id().equals(loaded.id()));
        check("创建时间一致", loaded.createdAt() == session.createdAt());

        boolean sameText = true;
        boolean sameCalls = true;
        for (int i = 0; i < Math.min(session.history().size(), loaded.history().size()); i++) {
            Message before = session.history().get(i);
            Message after = loaded.history().get(i);
            if (!before.role().equals(after.role()) || !before.content().equals(after.content())) {
                sameText = false;
            }
            if (!before.toolCalls().equals(after.toolCalls())) {
                sameCalls = false;
            }
        }
        check("每条 role / content 一致", sameText);
        check("tool_calls 没丢（id/name/arguments 全对得上）", sameCalls);

        Message tool = loaded.history().get(3);
        check("tool_call_id 没丢", "call_a".equals(tool.toolCallId()));
        check("tool 结果内容没丢", "1417 total".equals(tool.content()));
        check("assistant 的 tool_calls 还在", loaded.history().get(2).hasToolCalls());

        // usage 是存盘时单独补的字段，不在协议里——读回来也要还在
        Message withUsage = loaded.history().get(4);
        System.out.println("   读回的 usage：" + withUsage.usage());
        check("usage 存盘后还在", withUsage.usage() != null
                && withUsage.usage().totalTokens() == 2879);
        check("usage 不上协议（toWire 里没有 usage 键）",
                !withUsage.toWire().containsKey("usage"));
        check("其它消息没有 usage", loaded.history().get(3).usage() == null);

        try {
            store.load("20991231-235959");
            check("读不存在的会话要报错", false);
        } catch (RuntimeException e) {
            System.out.println("   " + e.getMessage());
            check("读不存在的会话报错并带上 id", e.getMessage().contains("20991231-235959"));
        }
    }

    // ========== ② list / latest ==========
    private static void listing(Path root) {
        System.out.println();
        System.out.println("② list() 与 latest()");
        SessionStore store = new SessionStore(root);

        Session newer = store.newSession();
        newer.history().add(Message.system("你是编程助手"));
        newer.history().add(Message.user("第二个会话"));
        sleep(20);   // 让两个文件的修改时间能分出先后
        store.save(newer);

        List<Session> all = store.list();
        System.out.println("   list() 拿到 " + all.size() + " 个会话");
        for (Session item : all) {
            System.out.println("   " + item.id() + "  " + item.history().size() + " 条  "
                    + Session.formatTime(item.updatedAt()));
        }

        check("list() 列出了两个会话", all.size() == 2);
        check("最新的排在最前面", newer.id().equals(all.get(0).id()));
        check("latest() 返回最近那个", newer.id().equals(store.latest().id()));
        check("条数能读出来", all.get(0).history().size() == 2);
        check("按修改时间倒序",
                all.get(0).updatedAt() >= all.get(all.size() - 1).updatedAt());

        SessionStore empty = new SessionStore(root.resolve("空目录"));
        check("一个会话都没有时 latest() 返回 null", empty.latest() == null);
        check("目录不存在时 list() 是空表", empty.list().isEmpty());
    }

    // ========== ③ 标题 / 置顶 落盘 + 旧文件兼容 ==========
    private static void titleAndPin(Path root) {
        System.out.println();
        System.out.println("③ title / pinned：落盘往返 + 旧文件兼容");
        SessionStore store = new SessionStore(root);

        // 命名 + 置顶，存了再读，字段要原样回来
        Session named = new Session("20200102-101010", 1_577_836_800_000L);
        named.history().add(Message.user("给这个会话起个名"));
        named.setTitle("  我的会话标题  ");   // 前后空白应被 trim
        named.setPinned(true);
        store.save(named);

        Session loaded = store.load(named.id());
        check("title 落盘读回一致（已 trim）", "我的会话标题".equals(loaded.title()));
        check("pinned 落盘读回为 true", loaded.pinned());

        // 未命名 / 未置顶：文件里不应出现这两个字段
        Session plain = new Session("20200102-111111", 1_577_836_800_000L);
        plain.history().add(Message.user("普通会话"));
        store.save(plain);

        String plainJson;
        try {
            plainJson = Files.readString(root.resolve(plain.id() + ".json"));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        check("未命名不写 title 字段", !plainJson.contains("\"title\""));
        check("未置顶不写 pinned 字段", !plainJson.contains("\"pinned\""));

        Session plainLoaded = store.load(plain.id());
        check("未命名 title 读回为 null", plainLoaded.title() == null);
        check("未置顶 pinned 读回为 false", !plainLoaded.pinned());

        // 置顶优先：置顶的老会话要排在未置顶的新会话前面（updatedAt 更大也没用）
        List<Session> all = store.list();
        System.out.println("   列表首个：" + all.get(0).id() + "（置顶=" + all.get(0).pinned() + "）");
        check("置顶会话排在未置顶之前", named.id().equals(all.get(0).id()));

        // 旧文件：完全没有 title / pinned 字段，应回落到 null / false
        String oldId = "20200102-121212";
        String oldJson = "{\"id\":\"" + oldId + "\",\"createdAt\":1577836800000,"
                + "\"messages\":[{\"role\":\"user\",\"content\":\"旧会话\"}]}";
        try {
            Files.writeString(root.resolve(oldId + ".json"), oldJson);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Session old = store.load(oldId);
        check("旧文件 title 默认 null", old.title() == null);
        check("旧文件 pinned 默认 false", !old.pinned());
        check("旧文件消息照常读出来", old.history().size() == 1);

        // setTitle(null) 清空回未命名
        loaded.setTitle(null);
        check("setTitle(null) 清空为未命名", loaded.title() == null);
        loaded.setTitle("   ");
        check("setTitle 全空白归一化为 null", loaded.title() == null);
    }

    // ========== ④ projectId：三态落盘往返 + 旧文件兼容 ==========
    private static void projectField(Path root) {
        System.out.println();
        System.out.println("④ projectId：默认项目 / 具体项目 / 无项目，三态都要往返");
        SessionStore store = new SessionStore(root);

        // 新会话默认属于 default——不写字段，跟老文件长得一样
        Session fresh = new Session("20200103-090000", 1_577_836_800_000L);
        check("新会话 projectId 默认是 default", Project.DEFAULT_ID.equals(fresh.projectId()));
        fresh.history().add(Message.user("默认项目的会话"));
        store.save(fresh);

        String freshJson;
        try {
            freshJson = Files.readString(root.resolve(fresh.id() + ".json"));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        check("默认项目不写 projectId 字段", !freshJson.contains("\"projectId\""));

        // 指定项目：字段要落盘，读回来还是它
        Session scoped = new Session("20200103-091500", 1_577_836_800_000L);
        scoped.setProjectId("p_20261213-101500-abcd");
        scoped.history().add(Message.user("属于第二个项目"));
        store.save(scoped);

        Session loaded = store.load(scoped.id());
        System.out.println("   读回 projectId：" + loaded.projectId());
        check("projectId 落盘读回一致",
                "p_20261213-101500-abcd".equals(loaded.projectId()));

        // null / 空白 = 无项目的通用对话（侧边栏"对话"区），不再回落到 default
        scoped.setProjectId(null);
        check("setProjectId(null) 得到无项目会话", scoped.projectId() == null);
        scoped.setProjectId("   ");
        check("setProjectId 全空白也是无项目", scoped.projectId() == null);
        scoped.setProjectId("  p_trimmed  ");
        check("setProjectId 会 trim", "p_trimmed".equals(scoped.projectId()));

        // ---- 无项目会话的落盘往返：null 必须能熬过一次存盘 ----
        Session chat = new Session("20200103-093000", 1_577_836_800_000L);
        chat.setProjectId(null);
        chat.history().add(Message.user("随口聊两句，不属于任何项目"));
        store.save(chat);

        Session chatLoaded = store.load(chat.id());
        System.out.println("   无项目会话读回 projectId：" + chatLoaded.projectId());
        check("无项目会话落盘后读回仍是 null", chatLoaded.projectId() == null);
        check("无项目会话的消息没丢", chatLoaded.history().size() == 1);

        String chatJson;
        try {
            chatJson = Files.readString(root.resolve(chat.id() + ".json"));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        // 字段必须存在且为空串：缺失代表"老文件=默认项目"，空串才是"无项目"
        check("无项目会话写了 projectId 字段", chatJson.contains("\"projectId\""));
        check("无项目会话的 projectId 是空串", chatJson.contains("\"projectId\" : \"\"")
                || chatJson.contains("\"projectId\":\"\""));

        // 旧文件（没有 projectId 字段）→ default，绝不能因为"读到 null"就变成无项目
        String oldId = "20200103-092000";
        String oldJson = "{\"id\":\"" + oldId + "\",\"createdAt\":1577836800000,"
                + "\"messages\":[{\"role\":\"user\",\"content\":\"升级前的会话\"}]}";
        try {
            Files.writeString(root.resolve(oldId + ".json"), oldJson);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Session old = store.load(oldId);
        check("旧文件缺 projectId 字段 → default", Project.DEFAULT_ID.equals(old.projectId()));
        check("旧文件消息照常读出来", old.history().size() == 1);

        // 手写的空串字段 → 无项目（和"字段缺失"必须区分开）
        String blankId = "20200103-094500";
        String blankJson = "{\"id\":\"" + blankId + "\",\"createdAt\":1577836800000,"
                + "\"projectId\":\"\","
                + "\"messages\":[{\"role\":\"user\",\"content\":\"无项目\"}]}";
        try {
            Files.writeString(root.resolve(blankId + ".json"), blankJson);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        check("projectId 为空串 → 无项目", store.load(blankId).projectId() == null);
    }

    // ========== ⑤ list(projectId) / listAll()：过滤与全量 ==========
    private static void projectFilter(Path root) {
        System.out.println();
        System.out.println("⑤ list(projectId) / listAll()：过滤、全量、无项目会话");
        Path dir = root.getParent().resolve("sessions-by-project");
        SessionStore store = new SessionStore(dir);

        Session inDefault = store.newSession();
        inDefault.setProjectId(Project.DEFAULT_ID);
        inDefault.history().add(Message.user("默认项目的第一个会话"));
        store.save(inDefault);

        Session inOther = store.newSession();
        inOther.setProjectId("p_other");
        inOther.history().add(Message.user("另一个项目的会话"));
        sleep(20);
        store.save(inOther);

        Session otherToo = new Session("20200104-101010", 1_577_836_800_000L);
        otherToo.setProjectId("p_other");
        otherToo.history().add(Message.user("另一个项目的第二个会话"));
        store.save(otherToo);

        List<Session> defaultOnly = store.list(Project.DEFAULT_ID);
        List<Session> otherOnly = store.list("p_other");
        List<Session> none = store.list("p_missing");
        List<Session> all = store.list();

        System.out.println("   全量 " + all.size() + " / default " + defaultOnly.size()
                + " / p_other " + otherOnly.size() + " / p_missing " + none.size());

        check("全量 list() 仍是 3 个", all.size() == 3);
        check("default 项目只有 1 个", defaultOnly.size() == 1);
        check("过滤出来的是同一个会话", inDefault.id().equals(defaultOnly.get(0).id()));
        check("p_other 项目有 2 个", otherOnly.size() == 2);
        check("p_other 里没有默认项目的会话",
                otherOnly.stream().noneMatch(s -> s.id().equals(inDefault.id())));
        check("不存在的项目返回空表", none.isEmpty());
        check("过滤结果也按 updatedAt 倒序",
                otherOnly.get(0).updatedAt() >= otherOnly.get(1).updatedAt());

        // null / 空白当 default 处理：WebServer 拿到的 activeProjectId 理论上不会 null，
        // 但少一层空指针总归是好事
        check("list(null) 等同 default", store.list(null).size() == 1);
        check("list(\"  \") 等同 default", store.list("   ").size() == 1);

        // ---- listAll()：全都要，含无项目会话 ----
        Session chat = store.newSession();
        chat.setProjectId(null);
        chat.history().add(Message.user("不属于任何项目的通用对话"));
        store.save(chat);

        List<Session> withChat = store.listAll();
        System.out.println("   加了无项目会话后 listAll() = " + withChat.size()
                + " / list() = " + store.list().size()
                + " / default = " + store.list(Project.DEFAULT_ID).size());
        check("listAll() 包含无项目会话", withChat.size() == 4);
        check("listAll() 里能找到那个无项目会话",
                withChat.stream().anyMatch(s -> s.id().equals(chat.id())));
        check("listAll() 与 list() 条数一致", withChat.size() == store.list().size());
        check("无项目会话不在 default 的列表里",
                store.list(Project.DEFAULT_ID).stream().noneMatch(s -> s.id().equals(chat.id())));
        check("无项目会话不在 p_other 的列表里",
                store.list("p_other").stream().noneMatch(s -> s.id().equals(chat.id())));

        // 排序规则不变：pinned 优先 + updatedAt 倒序
        chat.setPinned(true);
        store.save(chat);
        List<Session> pinnedFirst = store.listAll();
        check("无项目会话置顶后排在 listAll() 最前",
                chat.id().equals(pinnedFirst.get(0).id()));

        List<Session> sorted = new ArrayList<>(store.listAll());
        sorted.removeIf(Session::pinned);
        boolean descending = true;
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i - 1).updatedAt() < sorted.get(i).updatedAt()) {
                descending = false;
            }
        }
        check("listAll() 非置顶部分仍按 updatedAt 倒序", descending);
    }

    // ========== ⑥ truncate 的切点 ==========
    private static void truncate() {
        System.out.println();
        System.out.println("⑥ truncate()：切点不落在 tool 消息上");
        List<Message> history = new ArrayList<>();
        history.add(Message.system("你是助手"));
        history.add(Message.user("查一下代码行数"));
        history.add(new Message(Message.ASSISTANT, "",
                List.of(new ToolCall("c1", "run_command", "{}")), null));
        history.add(Message.tool("c1", "1417 total"));
        history.add(Message.assistant("一共 1417 行"));
        history.add(Message.user("那 core 呢"));
        history.add(Message.assistant("稍等"));

        // keepRecent=4 → 切点本来落在第 3 条（tool）上，必须回退到第 2 条（assistant）
        Compactor compactor = new Compactor(new MockChatModel(), 100, 4);
        List<Message> truncated = compactor.truncate(history);

        for (int i = 0; i < truncated.size(); i++) {
            Message m = truncated.get(i);
            System.out.println("   [" + i + "] " + m.role()
                    + (m.hasToolCalls() ? " tool_calls=" + m.toolCalls().get(0).name() : "")
                    + (Message.TOOL.equals(m.role()) ? " id=" + m.toolCallId() : ""));
        }

        check("条数变少", truncated.size() < history.size());
        check("第一条是 system", Message.SYSTEM.equals(truncated.get(0).role()));
        check("说明写进了 system",
                truncated.get(0).content().contains("【更早的对话已因超出上下文被丢弃】"));
        check("丢了几条写在说明里（1 条）",
                truncated.get(0).content().contains("共丢弃 1 条消息"));
        check("切点没落在 tool 消息上", !Message.TOOL.equals(truncated.get(1).role()));
        check("切点回退到了带 tool_calls 的 assistant", truncated.get(1).hasToolCalls());
        check("tool 消息紧跟在它的调用方后面", Message.TOOL.equals(truncated.get(2).role()));
        check("没有孤立的 tool 消息", noOrphanTool(truncated));
        check("原历史没被改动", history.size() == 7);

        // 没有 system 的历史也要能截断：说明本身就是 system，得排在最前面
        List<Message> noSystem = new ArrayList<>(history.subList(1, history.size()));
        List<Message> truncatedNoSystem = compactor.truncate(noSystem);
        check("无 system 时截完仍以 system 开头",
                Message.SYSTEM.equals(truncatedNoSystem.get(0).role()));
        check("无 system 时也没有孤立 tool", noOrphanTool(truncatedNoSystem));

        // 太短的历史没什么可丢的，原样返回
        List<Message> shortHistory = List.of(Message.system("你是助手"), Message.user("你好"));
        check("太短的历史原样返回",
                compactor.truncate(shortHistory).size() == shortHistory.size());
    }

    // ========== ⑦ 连续压缩失败 → 硬截断 ==========
    private static void loopFallback() {
        System.out.println();
        System.out.println("⑦ AgentLoop：连续 3 次压缩失败后强制截断");

        MockChatModel scripted = new MockChatModel();
        for (int i = 0; i < 5; i++) {
            scripted.thenToolCall("c" + i, "get_time", "{}");
        }
        scripted.thenReply("好了");

        // 摘要请求一律 429，其余照剧本演
        ChatModel alwaysFailing = new ChatModel() {
            @Override
            public String modelName() {
                return "always-429";
            }

            @Override
            public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
                boolean isSummaryRequest = messages.stream().anyMatch(m ->
                        Message.SYSTEM.equals(m.role()) && m.content().contains("对话压缩器"));
                if (isSummaryRequest) {
                    throw new IllegalStateException("模拟 429 限流");
                }
                return scripted.chat(messages, tools);
            }
        };

        List<String> failures = new ArrayList<>();
        List<int[]> truncations = new ArrayList<>();
        List<Integer> failuresAtTruncate = new ArrayList<>();

        ToolRegistry tools = new ToolRegistry().register(new GetTimeTool());
        AgentLoop agent = new AgentLoop(alwaysFailing, tools, 8, delta -> { },
                new LoopListener() {
                    @Override
                    public void onCompactFailed(String reason) {
                        failures.add(reason);
                    }

                    @Override
                    public void onTruncate(int before, int after) {
                        truncations.add(new int[]{before, after});
                        failuresAtTruncate.add(failures.size());
                    }
                })
                .compactor(new Compactor(alwaysFailing, 100, 2));

        // 问题写长一点，让估算值超过阈值 100
        agent.run("帮我看看这个项目的代码有多少行。".repeat(20));

        System.out.println("   压缩失败 " + failures.size() + " 次，截断 " + truncations.size()
                + " 次，最终历史 " + agent.history().size() + " 条");
        if (!truncations.isEmpty()) {
            System.out.println("   截断：" + truncations.get(0)[0] + " 条 → "
                    + truncations.get(0)[1] + " 条");
        }

        check("压缩确实失败过", failures.size() >= 3);
        check("触发了强制截断", truncations.size() == 1);
        check("截断发生在第 3 次连续失败时",
                !failuresAtTruncate.isEmpty() && failuresAtTruncate.get(0) == 3);
        check("截断后条数变少",
                !truncations.isEmpty() && truncations.get(0)[1] < truncations.get(0)[0]);
        check("截断后第一条是 system",
                Message.SYSTEM.equals(agent.history().get(0).role()));
        check("截断说明写进了 system", agent.history().get(0).content()
                .contains("【更早的对话已因超出上下文被丢弃】"));
        check("截断后没有孤立的 tool 消息", noOrphanTool(agent.history()));
    }

    /** 任何一条 tool 消息前面都必须是对应 id 的 assistant(tool_calls)，否则请求直接 400。 */
    private static boolean noOrphanTool(List<Message> messages) {
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (!Message.TOOL.equals(message.role())) {
                continue;
            }
            Message previous = i > 0 ? messages.get(i - 1) : null;
            if (previous == null || !previous.hasToolCalls()) {
                return false;
            }
            boolean matched = previous.toolCalls().stream()
                    .anyMatch(call -> call.id().equals(message.toolCallId()));
            if (!matched) {
                return false;
            }
        }
        return true;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录删不掉不影响验收结论，系统会自己回收
                }
            });
        } catch (IOException ignored) {
            // 同上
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
