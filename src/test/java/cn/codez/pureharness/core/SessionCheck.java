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

    // ========== ③ truncate 的切点 ==========
    private static void truncate() {
        System.out.println();
        System.out.println("③ truncate()：切点不落在 tool 消息上");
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

    // ========== ④ 连续压缩失败 → 硬截断 ==========
    private static void loopFallback() {
        System.out.println();
        System.out.println("④ AgentLoop：连续 3 次压缩失败后强制截断");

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
