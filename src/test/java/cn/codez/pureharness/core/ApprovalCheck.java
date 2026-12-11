package cn.codez.pureharness.core;

import cn.codez.pureharness.core.tools.FsReadTool;
import cn.codez.pureharness.core.tools.FsWriteTool;
import cn.codez.pureharness.core.tools.SubAgentTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.MockChatModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * 人工审批验收。四件事：
 * <ol>
 *   <li>只读工具不该烦人——不能每次都问</li>
 *   <li>拒绝之后文件真的没被写，而且模型收到的是"别重试"而不是异常</li>
 *   <li>选过"本次会话都批准"就不再问</li>
 *   <li>子代理的写操作也要过这道闸——否则它就是绕过审批的后门</li>
 * </ol>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class ApprovalCheck {

    private static int passed;
    private static int failed;

    private ApprovalCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pureharness-approval");
        try {
            Files.writeString(temp.resolve("a.txt"), "hello\n");
            Workspace workspace = new Workspace(temp);

            System.out.println("ApprovalCheck —— 人工审批");
            System.out.println("临时工作区：" + temp);
            System.out.println();

            testReadOnlyIsSilent(workspace);
            testAllow(workspace);
            testDeny(workspace);
            testAlways(workspace);
            testSubAgentAlsoAsks(workspace);
            testModes(workspace);
        } finally {
            deleteRecursively(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** ① 只读工具不问。 */
    private static void testReadOnlyIsSilent(Workspace workspace) {
        System.out.println("① 只读工具不触发审批");
        AtomicInteger asked = new AtomicInteger();

        ToolRegistry registry = new ToolRegistry()
                .register(new FsReadTool(workspace))
                .approver((tool, arguments) -> {
                    asked.incrementAndGet();
                    return Approver.Decision.ALLOW;
                });

        String result = registry.execute("fs_read", "{\"path\":\"a.txt\"}");
        System.out.println("   " + result.lines().findFirst().orElse(""));
        check("读文件没被拦下来", result.contains("hello"));
        check("一次都没问", asked.get() == 0);
    }

    /** ② 批准了就执行。 */
    private static void testAllow(Workspace workspace) {
        System.out.println();
        System.out.println("② 批准 → 执行");
        AtomicInteger asked = new AtomicInteger();

        ToolRegistry registry = new ToolRegistry()
                .register(new FsWriteTool(workspace))
                .approver((tool, arguments) -> {
                    asked.incrementAndGet();
                    return Approver.Decision.ALLOW;
                });

        String result = registry.execute("fs_write",
                "{\"path\":\"b.txt\",\"content\":\"写进去了\"}");
        System.out.println("   " + result);
        check("问了一次", asked.get() == 1);
        check("文件真的写了", Files.exists(workspace.resolve("b.txt")));
    }

    /** ③ 拒绝了就不执行，而且回给模型一段话。 */
    private static void testDeny(Workspace workspace) throws Exception {
        System.out.println();
        System.out.println("③ 拒绝 → 不执行，回一段话给模型");

        ToolRegistry registry = new ToolRegistry()
                .register(new FsWriteTool(workspace))
                .approver((tool, arguments) -> Approver.Decision.DENY);

        String result = registry.execute("fs_write",
                "{\"path\":\"c.txt\",\"content\":\"不该写\"}");
        System.out.println("   模型收到：" + result);
        check("返回拒绝说明", result.contains("用户拒绝了"));
        check("明确说了不要重试", result.contains("不要重试"));
        check("文件没被创建", !Files.exists(workspace.resolve("c.txt")));

        // 拒绝不该抛异常——抛了 AgentLoop 就断了
        boolean threw = false;
        try {
            registry.execute("fs_write", "{\"path\":\"d.txt\",\"content\":\"x\"}");
        } catch (RuntimeException e) {
            threw = true;
        }
        check("拒绝不抛异常（否则循环会断）", !threw);
    }

    /** ④ 选"本次会话都批准"之后不再问。 */
    private static void testAlways(Workspace workspace) {
        System.out.println();
        System.out.println("④ ALWAYS 之后不再问");
        AtomicInteger asked = new AtomicInteger();

        ToolRegistry registry = new ToolRegistry()
                .register(new FsWriteTool(workspace))
                .approver((tool, arguments) -> {
                    asked.incrementAndGet();
                    return Approver.Decision.ALWAYS;
                });

        registry.execute("fs_write", "{\"path\":\"e.txt\",\"content\":\"1\"}");
        registry.execute("fs_write", "{\"path\":\"f.txt\",\"content\":\"2\"}");
        registry.execute("fs_write", "{\"path\":\"g.txt\",\"content\":\"3\"}");

        System.out.println("   写了 3 次，问了 " + asked.get() + " 次");
        check("只问了一次", asked.get() == 1);
        check("三个文件都写了",
                Files.exists(workspace.resolve("e.txt"))
                        && Files.exists(workspace.resolve("f.txt"))
                        && Files.exists(workspace.resolve("g.txt")));
    }

    /** ⑤ 子代理写文件也要审批——否则它就是绕过审批的后门。 */
    private static void testSubAgentAlsoAsks(Workspace workspace) {
        System.out.println();
        System.out.println("⑤ 子代理的写操作也要过审批");
        AtomicInteger asked = new AtomicInteger();

        MockChatModel subScript = new MockChatModel()
                .thenToolCall("s1", "fs_write", "{\"path\":\"h.txt\",\"content\":\"子代理写的\"}")
                .thenReply("写不了");

        Router router = new Router(
                new MockChatModel()
                        .thenToolCall("c1", "task", "{\"prompt\":\"建个文件\"}")
                        .thenReply("子代理说被拒了"),
                subScript);

        SubAgentTool taskTool = new SubAgentTool(router, workspace)
                .approver((tool, arguments) -> {
                    asked.incrementAndGet();
                    return Approver.Decision.DENY;
                });

        new AgentLoop(router, new ToolRegistry().register(taskTool), 5).run("建个文件");

        System.out.println("   审批被调用 " + asked.get() + " 次");
        check("子代理的写操作触发了审批", asked.get() == 1);
        check("被拒后文件没被创建", !Files.exists(workspace.resolve("h.txt")));
    }

    /**
     * ⑥ 三档模式 × 三个风险等级。
     * <p>
     * 这张表就是 Codex 那个下拉菜单背后的全部逻辑。
     */
    private static void testModes(Workspace workspace) {
        System.out.println();
        System.out.println("⑥ 三档模式（读=LOW / 命令=MEDIUM / 写=HIGH）");
        System.out.println("   档位              读  命令  写");

        for (ApprovalMode mode : ApprovalMode.values()) {
            AtomicInteger asked = new AtomicInteger();

            ToolRegistry registry = new ToolRegistry()
                    .mode(mode)
                    .approver((tool, arguments) -> {
                        asked.incrementAndGet();
                        return Approver.Decision.ALLOW;
                    })
                    .register(new FsReadTool(workspace))
                    .register(new cn.codez.pureharness.core.tools.RunCommandTool(workspace))
                    .register(new FsWriteTool(workspace));

            registry.execute("fs_read", "{\"path\":\"a.txt\"}");
            int afterRead = asked.get();
            registry.execute("run_command", "{\"command\":\"ls\"}");
            int afterCommand = asked.get();
            registry.execute("fs_write",
                    "{\"path\":\"mode-" + mode + ".txt\",\"content\":\"x\"}");
            int afterWrite = asked.get();

            String marks = String.format("%-16s %s   %s     %s",
                    mode.label(),
                    afterRead > 0 ? "问" : "放",
                    afterCommand > afterRead ? "问" : "放",
                    afterWrite > afterCommand ? "问" : "放");
            System.out.println("   " + marks);

            switch (mode) {
                case CONFIRM_CHANGES -> {
                    check("CONFIRM_CHANGES：读不问", afterRead == 0);
                    check("CONFIRM_CHANGES：命令要问", afterCommand == 1);
                    check("CONFIRM_CHANGES：写要问", afterWrite == 2);
                }
                case AUTO -> {
                    check("AUTO：读不问", afterRead == 0);
                    check("AUTO：命令不问", afterCommand == 0);
                    check("AUTO：写要问", afterWrite == 1);
                }
                case FULL_ACCESS -> check("FULL_ACCESS：一次都不问", afterWrite == 0);
            }
        }
    }

    /** 按 system 提示区分主代理和子代理。 */
    private static final class Router implements ChatModel {

        private final MockChatModel mainScript;
        private final MockChatModel subScript;

        Router(MockChatModel mainScript, MockChatModel subScript) {
            this.mainScript = mainScript;
            this.subScript = subScript;
        }

        @Override
        public String modelName() {
            return "router";
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
            boolean isSub = messages.stream().anyMatch(m ->
                    Message.SYSTEM.equals(m.role())
                            && (m.content().contains("调研助手") || m.content().contains("独立的执行者")));
            return (isSub ? subScript : mainScript).chat(messages, tools);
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
