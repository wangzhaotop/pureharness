package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.SubAgentTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.MockChatModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 子代理验收。要证明三件事：
 * <ol>
 *   <li><b>上下文隔离</b>——子代理读的一堆东西不进主上下文，主上下文只多一条 tool 消息</li>
 *   <li><b>只读</b>——子代理拿不到 fs_write</li>
 *   <li><b>不递归</b>——子代理拿不到 task 自己</li>
 * </ol>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class SubAgentCheck {

    private static int passed;
    private static int failed;

    private SubAgentCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-subagent");
        try {
            Files.writeString(temp.resolve("a.txt"), "hello\n");
            Workspace workspace = new Workspace(temp);

            System.out.println("SubAgentCheck —— 子代理");
            System.out.println("临时工作区：" + temp);
            System.out.println();

            testIsolation(workspace);
            testWritePermission(workspace);
            testNoRecursion(workspace);
            testContextPassing(workspace);
        } finally {
            deleteRecursively(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** ① 子代理干完活，主上下文只多一条 tool 消息。 */
    private static void testIsolation(Workspace workspace) {
        System.out.println("① 上下文隔离");

        Router router = new Router(
                new MockChatModel()
                        .thenToolCall("c1", "task", "{\"prompt\":\"看看 a.txt 里有什么\"}")
                        .thenReply("a.txt 里是 hello"),
                new MockChatModel()
                        .thenToolCall("s1", "fs_read", "{\"path\":\"a.txt\"}")
                        .thenReply("a.txt 的内容是 hello"));

        ToolRegistry mainTools = new ToolRegistry()
                .register(new SubAgentTool(router, workspace));

        AgentLoop main = new AgentLoop(router, mainTools, 5);
        String answer = main.run("a.txt 里有什么");

        List<Message> history = main.history();
        for (int i = 0; i < history.size(); i++) {
            Message m = history.get(i);
            String preview = m.content().lines().findFirst().orElse("");
            System.out.println("   [" + i + "] " + m.role() + "  "
                    + (preview.length() > 60 ? preview.substring(0, 60) + "…" : preview));
        }

        check("主代理拿到最终回答", "a.txt 里是 hello".equals(answer));
        check("主历史只有 4 条（user / assistant / tool / assistant）", history.size() == 4);
        check("主历史里只有一条 tool 消息",
                history.stream().filter(m -> Message.TOOL.equals(m.role())).count() == 1);

        String toolResult = history.stream()
                .filter(m -> Message.TOOL.equals(m.role()))
                .findFirst().map(Message::content).orElse("");
        check("tool 结果是子代理的结论", toolResult.contains("a.txt 的内容是 hello"));
        check("带上了子代理的开销统计", toolResult.contains("子代理用了"));
        check("子代理读到的带行号原文没进主上下文",
                !toolResult.contains("    1| hello"));

        // 主代理自己只调了 1 次模型（另外 2 次是子代理的）
        check("主代理调用次数 = 2", router.mainCalls == 2);
        check("子代理调用次数 = 2", router.subCalls == 2);
    }

    /** ② 默认能写，只读模式下不能写。 */
    private static void testWritePermission(Workspace workspace) throws Exception {
        System.out.println();
        System.out.println("② 写权限：默认能写，只读模式下不能");

        String withEdit = subToolResult(workspace, "fs_edit",
                "{\"path\":\"a.txt\",\"old_string\":\"hello\",\"new_string\":\"hi\"}", false);
        System.out.println("   默认模式 fs_edit：" + firstLine(withEdit));
        // 注意要同时验"非空"——空字符串也能通过 contains 的反向断言，那是假通过
        check("默认模式有 fs_edit", !withEdit.isBlank() && !withEdit.contains("不存在名为 fs_edit"));
        check("fs_edit 真的改了文件", Files.readString(workspace.root().resolve("a.txt")).startsWith("hi"));

        String noEdit = subToolResult(workspace, "fs_edit",
                "{\"path\":\"a.txt\",\"old_string\":\"hi\",\"new_string\":\"x\"}", true);
        System.out.println("   只读模式 fs_edit：" + firstLine(noEdit));
        check("只读模式没有 fs_edit", noEdit.contains("不存在名为 fs_edit"));

        String withWrite = subToolResult(workspace, "fs_write",
                "{\"path\":\"a.txt\",\"content\":\"改掉\"}", false);
        System.out.println("   默认模式：" + firstLine(withWrite));
        check("默认模式有 fs_write", !withWrite.isBlank() && !withWrite.contains("不存在名为 fs_write"));

        String noWrite = subToolResult(workspace, "fs_write",
                "{\"path\":\"a.txt\",\"content\":\"改掉\"}", true);
        System.out.println("   只读模式：" + firstLine(noWrite));
        check("只读模式没有 fs_write", noWrite.contains("不存在名为 fs_write"));
    }

    /** ③ 两种模式下都拿不到 task 自己。 */
    private static void testNoRecursion(Workspace workspace) {
        System.out.println();
        System.out.println("③ 子代理不能递归（两种模式都验）");

        String full = subToolResult(workspace, "task", "{\"prompt\":\"再派一个\"}", false);
        System.out.println("   默认模式：" + firstLine(full));
        check("默认模式没有 task", full.contains("不存在名为 task"));

        String ro = subToolResult(workspace, "task", "{\"prompt\":\"再派一个\"}", true);
        System.out.println("   只读模式：" + firstLine(ro));
        check("只读模式也没有 task", ro.contains("不存在名为 task"));
    }

    /**
     * 让子代理去调一个工具，把子代理收到的工具结果捞回来。
     * 这是最直接的验法——不看代码，看它实际拿到了什么。
     */
    private static String subToolResult(Workspace workspace, String toolName,
                                        String argumentsJson, boolean readOnly) {
        RecordingModel sub = new RecordingModel(new MockChatModel()
                .thenToolCall("s1", toolName, argumentsJson)
                .thenReply("好"));

        Router router = new Router(
                new MockChatModel()
                        .thenToolCall("c1", "task", "{\"prompt\":\"做点事\"}")
                        .thenReply("done"),
                sub);

        SubAgentTool tool = new SubAgentTool(router, workspace);
        if (readOnly) {
            tool.readOnly(true);
        }

        new AgentLoop(router, new ToolRegistry().register(tool), 5).run("跑一下");
        return sub.toolResults().stream().findFirst().orElse("");
    }

    private static String firstLine(String text) {
        return text.lines().findFirst().orElse("");
    }

    /** ④ context 参数能把主对话的背景带过去。 */
    private static void testContextPassing(Workspace workspace) {
        System.out.println();
        System.out.println("④ context 参数：把背景带进子代理");

        Router router = new Router(
                new MockChatModel()
                        .thenToolCall("c1", "task", "{\"prompt\":\"找出最长的类\","
                                + "\"context\":\"用户要求用中文回答，并且给具体行数\"}")
                        .thenReply("最长的是 X"),
                new MockChatModel().thenReply("X 是 343 行"));

        AgentLoop main = new AgentLoop(router,
                new ToolRegistry().register(new SubAgentTool(router, workspace)), 5);
        main.run("找出最长的类");

        String seen = router.subPrompts().get(0);
        System.out.println("   子代理收到的 user 消息：");
        seen.lines().forEach(line -> System.out.println("     " + line));
        check("背景被拼进去了", seen.contains("【背景】") && seen.contains("用户要求用中文回答"));
        check("任务被拼进去了", seen.contains("【任务】") && seen.contains("找出最长的类"));

        // 不传 context 时不应该凭空多出一段
        Router plain = new Router(
                new MockChatModel()
                        .thenToolCall("c1", "task", "{\"prompt\":\"只做这个\"}")
                        .thenReply("好"),
                new MockChatModel().thenReply("done"));
        new AgentLoop(plain, new ToolRegistry().register(new SubAgentTool(plain, workspace)), 5)
                .run("跑一下");
        String seenPlain = plain.subPrompts().get(0);
        check("不传 context 时没有【背景】段", !seenPlain.contains("【背景】"));
        check("prompt 原样传下去", seenPlain.equals("只做这个"));
    }

    // ============================================================
    // 测试替身
    // ============================================================

    /** 按 system 提示区分"主代理"和"子代理"，各自喂不同的剧本。 */
    private static final class Router implements ChatModel {

        private final MockChatModel mainScript;
        private final ChatModel subScript;
        private final List<String> subPrompts = new ArrayList<>();
        private int mainCalls;
        private int subCalls;

        Router(MockChatModel mainScript, ChatModel subScript) {
            this.mainScript = mainScript;
            this.subScript = subScript;
        }

        List<String> subPrompts() {
            return subPrompts;
        }

        @Override
        public String modelName() {
            return "router";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            // 子代理的 system 有两种：只读模式是"调研助手"，全量模式是"独立的执行者"
            boolean isSub = messages.stream().anyMatch(m ->
                    Message.SYSTEM.equals(m.role())
                            && (m.content().contains("调研助手") || m.content().contains("独立的执行者")));
            if (isSub) {
                subCalls++;
                // 记下子代理收到的第一条 user 消息（就是传进去的任务）
                messages.stream()
                        .filter(m -> Message.USER.equals(m.role()))
                        .findFirst()
                        .ifPresent(m -> subPrompts.add(m.content()));
                return subScript.chat(messages, tools);
            }
            mainCalls++;
            return mainScript.chat(messages, tools);
        }
    }

    /** 记账：把每次收到的 tool 消息内容留下来，方便断言"子代理到底拿到了什么"。 */
    private static final class RecordingModel implements ChatModel {

        private final MockChatModel script;
        private final List<String> toolResults = new ArrayList<>();

        RecordingModel(MockChatModel script) {
            this.script = script;
        }

        List<String> toolResults() {
            return toolResults;
        }

        @Override
        public String modelName() {
            return "recording";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            messages.stream()
                    .filter(m -> Message.TOOL.equals(m.role()))
                    .forEach(m -> toolResults.add(m.content()));
            return script.chat(messages, tools);
        }
    }

    private static void deleteRecursively(Path path) {
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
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
