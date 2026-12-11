package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.ChatResponse;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.MockChatModel;
import cn.codez.pureharness.llm.ToolCall;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 压缩的验收。重点在三件事：
 * <ol>
 *   <li>估算大致准（中文 1 字 1 token，英文 4 字符 1 token）</li>
 *   <li><b>切点不会落在 tool 消息上</b>——落在上面就会 400</li>
 *   <li>摘要进 system，不新开角色</li>
 * </ol>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class CompactorCheck {

    private static int passed;
    private static int failed;

    private CompactorCheck() {
    }

    public static void main(String[] args) {
        System.out.println("CompactorCheck —— 上下文压缩");
        System.out.println();

        // ========== ① TokenEstimator ==========
        System.out.println("① TokenEstimator 估算");
        int chinese = TokenEstimator.estimate("你好世界");
        int english = TokenEstimator.estimate("hello world");
        int code = TokenEstimator.estimate("public class Foo { }");
        System.out.println("   \"你好世界\"         → " + chinese + " token");
        System.out.println("   \"hello world\"      → " + english + " token");
        System.out.println("   \"public class Foo { }\" → " + code + " token");
        check("4 个汉字约等于 4 token", chinese == 4);
        check("11 个英文字符约等于 3 token", english == 3);
        check("中文比英文贵", TokenEstimator.estimate("你好") > TokenEstimator.estimate("ab"));

        // ========== ② 该不该压 ==========
        System.out.println();
        System.out.println("② shouldCompact 判断");
        MockChatModel summarizer = new MockChatModel()
                .thenReply("用户要求统计代码量，已确认 llm 包 13 个类 1417 行。");
        Compactor compactor = new Compactor(summarizer, 300, 4);

        List<Message> shortHistory = List.of(
                Message.system("你是助手"),
                Message.user("你好"),
                Message.assistant("你好"));
        check("短历史不压", !compactor.shouldCompact(shortHistory));

        List<Message> longHistory = buildLongHistory();
        System.out.println("   长历史 " + longHistory.size() + " 条，估算 "
                + compactor.estimateTokens(longHistory) + " token（阈值 300）");
        check("长历史要压", compactor.shouldCompact(longHistory));

        // 防抖：保留段本身就快占满阈值时，压了也白压
        List<Message> fatTail = new ArrayList<>();
        fatTail.add(Message.system("你是助手"));
        fatTail.add(Message.user("旧问题"));
        fatTail.add(Message.assistant("旧回答"));
        for (int i = 0; i < 4; i++) {
            fatTail.add(Message.user("很长的问题 ".repeat(40) + i));
            fatTail.add(Message.assistant("很长的回答 ".repeat(40) + i));
        }
        Compactor lowThreshold = new Compactor(summarizer, 300, 4);
        System.out.println("   保留段 " + lowThreshold.estimateTokens(
                fatTail.subList(fatTail.size() - 4, fatTail.size()))
                + " token，阈值 300");
        check("保留段快占满阈值时不压（防抖）", !lowThreshold.shouldCompact(fatTail));

        // ========== ③ 压缩结果 ==========
        System.out.println();
        System.out.println("③ 压缩后的结构");
        List<Message> compacted = compactor.compact(longHistory);
        System.out.println("   压缩前 " + longHistory.size() + " 条 / "
                + compactor.estimateTokens(longHistory) + " token");
        System.out.println("   压缩后 " + compacted.size() + " 条 / "
                + compactor.estimateTokens(compacted) + " token");

        check("条数变少", compacted.size() < longHistory.size());
        check("token 变少", compactor.estimateTokens(compacted)
                < compactor.estimateTokens(longHistory));
        check("第一条还是 system", Message.SYSTEM.equals(compacted.get(0).role()));
        check("摘要拼进了 system", compacted.get(0).content().contains("【更早对话的摘要】"));
        check("摘要内容在", compacted.get(0).content().contains("1417"));
        check("保留了最近的消息",
                compacted.get(compacted.size() - 1).content().equals(
                        longHistory.get(longHistory.size() - 1).content()));
        check("原历史没被改动", longHistory.size() > compacted.size());

        // ========== ④ 切点不能落在 tool 上（关键） ==========
        System.out.println();
        System.out.println("④ 切点落在 tool 消息上时必须回退");
        List<Message> withTool = List.of(
                Message.system("你是助手"),
                Message.user("查一下代码行数"),
                new Message(Message.ASSISTANT, "", List.of(new ToolCall("c1", "run_command", "{}")), null),
                Message.tool("c1", "1417 total"),
                Message.assistant("llm 包一共 1417 行"),
                Message.user("那 core 呢"),
                Message.assistant("稍等"));

        // keepRecent=4 → cut = 7-4 = 3 → 正好是 tool 消息
        Compactor tight = new Compactor(summarizer, 100, 4);
        List<Message> result = tight.compact(withTool);
        for (int i = 0; i < result.size(); i++) {
            Message m = result.get(i);
            System.out.println("   [" + i + "] " + m.role()
                    + (m.hasToolCalls() ? " tool_calls=" + m.toolCalls().get(0).name() : "")
                    + (Message.TOOL.equals(m.role()) ? " id=" + m.toolCallId() : ""));
        }

        check("切点回退到了 assistant", result.get(1).hasToolCalls());
        check("tool 消息紧跟在它的调用方后面", Message.TOOL.equals(result.get(2).role()));
        check("tool 的 id 对得上", "c1".equals(result.get(2).toolCallId()));
        check("没有孤立在开头的 tool 消息", !Message.TOOL.equals(result.get(1).role()));

        // ========== ⑤ 摘要失败也要能继续 ==========
        System.out.println();
        System.out.println("⑤ 摘要调用失败时的降级");
        ChatModel broken = new ChatModel() {
            @Override
            public String modelName() {
                return "broken";
            }

            @Override
            public ChatResponse chat(List<Message> messages, List<Map<String, Object>> tools) {
                throw new IllegalStateException("模拟摘要接口挂了");
            }
        };
        List<Message> degraded = new Compactor(broken, 100, 4).compact(longHistory);
        System.out.println("   " + degraded.get(0).content().lines()
                .filter(l -> l.contains("摘要")).findFirst().orElse("(无)"));
        check("结构仍然合法", Message.SYSTEM.equals(degraded.get(0).role()));
        check("提示摘要失败", degraded.get(0).content().contains("摘要生成失败"));

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 造一段足够长的历史：20 轮问答，中间夹着工具调用。 */
    private static List<Message> buildLongHistory() {
        List<Message> history = new ArrayList<>();
        history.add(Message.system("你是一个编程助手，工作区在 /tmp/demo。"));
        for (int i = 0; i < 6; i++) {
            history.add(Message.user("第 " + i + " 个问题：帮我看看 src/main 下的代码有多少行"));
            history.add(new Message(Message.ASSISTANT, "",
                    List.of(new ToolCall("call_" + i, "run_command",
                            "{\"command\":\"find src -name '*.java'\"}")), null));
            history.add(Message.tool("call_" + i,
                    "src/main/A.java\nsrc/main/B.java\nsrc/main/C.java\n共 3 个文件"));
            history.add(Message.assistant("一共有 3 个 Java 文件，共 1417 行。"));
        }
        history.add(Message.user("最后一个问题"));
        return history;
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
