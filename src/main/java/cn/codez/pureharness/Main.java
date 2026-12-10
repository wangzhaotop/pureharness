package cn.codez.pureharness;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.LoopListener;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.LlmException;
import cn.codez.pureharness.llm.ModelConfig;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.llm.Trace;

import java.util.Arrays;
import java.util.Scanner;
import java.util.stream.Collectors;

/**
 * 命令行入口。一个能对话、能调工具的完整 Agent。
 * <p>
 * 用法：
 * <pre>
 * mvn -q compile exec:java                      # Mock 模式，不联网
 * PUREHARNESS_API_KEY=sk-xxx mvn -q compile exec:java    # 接真模型
 * mvn -q compile exec:java -Dexec.args="--trace"         # 顺便打报文
 * </pre>
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        Trace.enable(Arrays.asList(args).contains("--trace"));

        ChatModel model = ModelConfig.create();

        ToolRegistry tools = new ToolRegistry()
                .register(new GetTimeTool())
                .register(new CalculatorTool());

        AgentLoop agent = new AgentLoop(model, tools, 8,
                delta -> System.out.print(delta), PRINTER);
        // 实验开关：只在第一轮带工具（默认关闭）
        if (Arrays.asList(args).contains("--tools-first-round")) {
            agent.toolsOnlyFirstRound(true);
            System.out.println("⚠ 实验模式：只在第一轮带工具，后续轮次不带");
        }
        agent.system("你是一个助手。需要查时间或算数时必须调用工具，不要自己心算或猜测。");

        System.out.println("pureharness —— 手搓的 Agent Harness");
        System.out.println("模型：" + ModelConfig.describe());
        System.out.println("工具：" + tools.all().stream().map(Tool::name).collect(Collectors.joining(", ")));
        System.out.println("输入 exit 退出" + (Trace.enabled() ? "（报文观察已开启）" : ""));
        System.out.println();

        try (Scanner scanner = new Scanner(System.in)) {
            while (true) {
                System.out.print("你 > ");
                if (!scanner.hasNextLine()) {
                    break;
                }
                String line = scanner.nextLine().strip();
                if (line.isEmpty()) {
                    continue;
                }
                if ("exit".equalsIgnoreCase(line) || "quit".equalsIgnoreCase(line)) {
                    break;
                }

                System.out.print("AI > ");
                try {
                    agent.run(line);
                    System.out.println();
                } catch (LlmException e) {
                    System.out.println();
                    System.out.println("[错误] " + e.getMessage());
                }
            }
        }
        System.out.println("再见。");
    }

    /** 把工具调用打到屏幕上——这是"执行全程可见"的最小实现。 */
    private static final LoopListener PRINTER = new LoopListener() {

        @Override
        public void onToolCall(ToolCall call) {
            System.out.println();
            System.out.println("  ⚙ 调用 " + call.name() + " " + call.arguments());
        }

        @Override
        public void onToolResult(ToolCall call, String result) {
            System.out.println("  ↩ " + result);
        }
    };
}
