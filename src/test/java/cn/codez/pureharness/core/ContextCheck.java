package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Usage;

import java.util.List;
import java.util.Map;

/**
 * ContextReport 验收。
 * <p>
 * 重点不是数字精确，而是<b>一个 token 只能进一个桶</b>：
 * system / tools / skills / toolResults / conversation 五类相加必须等于 used，
 * 不能把工具 schema 算进会话，也不能把 skill 正文算成普通工具结果。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public final class ContextCheck {

    private static int passed;
    private static int failed;

    private ContextCheck() {
    }

    public static void main(String[] args) {
        run();
        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run() {
        String skillSection = "\n\n可用技能（先看描述）：\n- code-review: 审查代码变更\n";
        String systemText = "BASE-PROMPT" + skillSection
                + "\n---\n【更早对话的摘要】\nSUMMARY-CONTENT";

        List<Message> history = List.of(
                Message.system(systemText),
                Message.user("看看 a.java"),
                new Message(Message.ASSISTANT, "",
                        List.of(new ToolCall("c1", "fs_read", "{\"path\":\"a.java\"}")), null),
                Message.tool("c1", "class A { /* 一堆源码 */ }"),
                Message.assistant("a.java 里是 A 类"),
                Message.user("再 review 一下"),
                new Message(Message.ASSISTANT, "",
                        List.of(new ToolCall("c2", "skill_view", "{\"name\":\"code-review\"}")), null),
                Message.tool("c2", "SKILL-BODY：按四层检查……"),
                Message.assistant("好的，按技能执行")
        );

        List<Map<String, Object>> schemas = List.of(
                Map.of("type", "function", "function", Map.of(
                        "name", "fs_read",
                        "description", "读文件",
                        "parameters", Map.of("type", "object"))),
                Map.of("type", "function", "function", Map.of(
                        "name", "skill_view",
                        "description", "加载技能正文",
                        "parameters", Map.of("type", "object")))
        );

        ContextReport report = ContextReport.of(
                history, schemas, skillSection,
                new Usage(1000, 100, 1100, 800),
                10_000, 5_000);

        System.out.println("ContextCheck —— 上下文拆解");
        System.out.println(report.render());
        System.out.println();

        // ========== ① 分桶 ==========
        long partSum = report.parts().stream().mapToLong(ContextReport.Part::tokens).sum();
        check("五类相加 = used", partSum == report.usedTokens());
        check("包含 system", hasPart(report, "system"));
        check("包含 tools", hasPart(report, "tools"));
        check("包含 skills", hasPart(report, "skills"));
        check("包含 toolResults", hasPart(report, "toolResults"));
        check("包含 conversation", hasPart(report, "conversation"));

        // ========== ② system 拆分 ==========
        check("摘要被单独切出来", report.summaryTokens() > 0);
        check("技能 L1 被单独切出来", report.skillL1Tokens() > 0);
        check("system 仍是最大固定桶之一", part(report, "system").tokens() > 0);

        // ========== ③ 工具 / 技能分类 ==========
        check("工具 schema 独立计算", part(report, "tools").tokens() > 0);
        check("fs_read 的结果算工具结果",
                report.tools().stream().anyMatch(tool ->
                        "fs_read".equals(tool.name()) && tool.resultTokens() > 0));
        check("skill_view 的结果算技能",
                report.tools().stream().anyMatch(tool ->
                        "skill_view".equals(tool.name()) && tool.resultTokens() > 0));
        check("技能加载计入 skillLoaded", report.skillLoadedTokens() > 0);

        // ========== ④ 轮次 / 工具 ==========
        check("识别两轮用户消息", report.turns() == 2);
        check("轮次拆成两条", report.rounds().size() == 2);
        check("每轮 token 都 > 0", report.rounds().stream()
                .allMatch(round -> round.tokens() > 0));
        check("工具清单含 fs_read", report.tools().stream()
                .anyMatch(tool -> "fs_read".equals(tool.name())));
        check("工具清单含 skill_view", report.tools().stream()
                .anyMatch(tool -> "skill_view".equals(tool.name())));

        // ========== ⑤ 窗口 / 缓存 ==========
        check("剩余 = 窗口 - 已用",
                report.remainingTokens() == 10_000 - report.usedTokens());
        check("缓存被识别", report.cacheReported());
        check("缓存命中率 80%", Math.abs(report.cacheHitRate() - 0.8) < 0.0001);
        check("渲染包含缓存行", report.render().contains("缓存"));
        check("渲染包含压缩阈值", report.render().contains("压缩阈值"));

        // ========== ⑥ Usage 多厂商缓存字段 ==========
        Usage openAi = Usage.fromWire(Map.of(
                "prompt_tokens", 100,
                "completion_tokens", 10,
                "total_tokens", 110,
                "prompt_tokens_details", Map.of("cached_tokens", 80)));
        check("解析 OpenAI cached_tokens", openAi.cachedTokens() == 80);

        Usage deepSeek = Usage.fromWire(Map.of(
                "prompt_tokens", 100,
                "completion_tokens", 10,
                "total_tokens", 110,
                "prompt_cache_hit_tokens", 60));
        check("解析 DeepSeek 缓存字段", deepSeek.cachedTokens() == 60);

        // ========== ⑦ 空上下文 ==========
        ContextReport empty = ContextReport.of(
                List.of(), List.of(), "", Usage.ZERO, 10_000, 5_000);
        check("空历史不崩", empty.usedTokens() == 0);
        check("空历史没有轮次", empty.rounds().isEmpty());
        check("空历史显示未上报", empty.render().contains("未上报"));

        ContextReport noSystem = ContextReport.of(
                List.of(Message.user("只有用户消息")),
                List.of(), "", Usage.ZERO, 10_000, 5_000);
        check("没有 system 也能拆", noSystem.usedTokens() > 0);
        check("没有 system 时系统桶为 0", part(noSystem, "system").tokens() == 0);
    }

    private static boolean hasPart(ContextReport report, String key) {
        return report.parts().stream().anyMatch(part -> key.equals(part.key()));
    }

    private static ContextReport.Part part(ContextReport report, String key) {
        return report.parts().stream()
                .filter(part -> key.equals(part.key()))
                .findFirst()
                .orElse(new ContextReport.Part(key, key, 0, 0));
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
