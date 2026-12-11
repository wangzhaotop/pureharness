package cn.codez.pureharness;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.Compactor;
import cn.codez.pureharness.core.LoopListener;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.FsGlobTool;
import cn.codez.pureharness.core.tools.FsGrepTool;
import cn.codez.pureharness.core.tools.FsReadTool;
import cn.codez.pureharness.core.tools.FsWriteTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.core.tools.RunCommandTool;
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
        Workspace workspace = Workspace.currentDir();

        ToolRegistry tools = new ToolRegistry()
                .register(new GetTimeTool())
                .register(new CalculatorTool())
                .register(new FsReadTool(workspace))
                .register(new FsGlobTool(workspace))
                .register(new FsGrepTool(workspace))
                .register(new FsWriteTool(workspace))
                .register(new RunCommandTool(workspace));

        AgentLoop agent = new AgentLoop(model, tools, 10,
                delta -> System.out.print(delta), PRINTER)
                // 推理模型的思考内容用灰色输出，跟正文区分开
                .onReasoning(delta -> System.out.print("\033[90m" + delta + "\033[0m"))
                // 历史超过阈值就压缩（默认 32K token，保留最近 6 条）
                .compactor(new Compactor(model,
                        ModelConfig.compactThreshold(), ModelConfig.compactKeepRecent()));
        agent.system("""
                你是一个跑在命令行里的编程助手，能读写文件、搜索代码、执行只读命令。

                工作习惯：
                - 找东西先用 fs_glob / fs_grep 缩小范围，别一上来就读整个文件
                - 读文件用 offset/limit 分段，不要一次读完几千行
                - 需要算数或查时间时调用工具，不要心算或猜
                - 说不确定的事之前，先查证
                """);

        System.out.println("pureharness —— 手搓的 Agent Harness");
        System.out.println("模型：" + ModelConfig.describe());
        System.out.println("工作区：" + workspace.root());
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

        @Override
        public void onCompact(int before, int after) {
            System.out.println();
            System.out.println("  ⚠ 上下文压缩：" + before + " 条 → " + after + " 条");
        }

        @Override
        public void onCompactFailed(String reason) {
            System.out.println();
            System.out.println("  ⚠ 压缩失败，历史保持原样，下轮再试：" + reason);
        }
    };
}
