package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.Approver;
import cn.codez.pureharness.core.Args;
import cn.codez.pureharness.core.Compactor;
import cn.codez.pureharness.core.LoopListener;
import cn.codez.pureharness.core.Risk;
import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.TokenEstimator;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.llm.ChatModel;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 子代理：派一个独立上下文的迷你 agent 去干活，只把结论带回来。
 * <p>
 * <b>解决什么问题</b>：让它调研一个项目，主 agent 自己读 20 个文件——主上下文里
 * 塞满了源码细节，你后面问什么都答不准，而且几万 token 一直挂着。
 * <p>
 * 有了子代理：
 * <pre>
 * 主 Agent（干净）
 *    └── 派生 子 Agent（独立 history，读 20 个文件）
 *           └── 只返回一句结论
 * </pre>
 * 主上下文里只多一条 tool 消息。
 * <p>
 * <b>和压缩的关系</b>：压缩是事后补救（已经脏了再洗），子代理是事前隔离（根本不脏）。
 * <p>
 * <b>三条硬约束</b>：
 * <ol>
 *   <li><b>只给只读工具</b>——子代理不该改任何文件，所以工具集里没有 {@code fs_write}</li>
 *   <li><b>不能递归</b>——它的工具集里没有 {@code task} 自己，否则会无限套娃</li>
 *   <li><b>上下文隔离</b>——每次调用都是全新的 history，它看不到主对话</li>
 * </ol>
 * 第 3 条有个副作用：{@code prompt} 必须写得**自包含**，否则子代理一脸懵。
 * 这个要求写在工具描述里，让模型自己注意。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class SubAgentTool implements Tool {

    /** 子代理最多转几轮。它上下文更短命，钻牛角尖的代价更大。 */
    private static final int DEFAULT_MAX_ROUNDS = 6;

    /** 子代理的压缩阈值。比主 agent 低——它的历史通常几轮就结束。 */
    private static final int SUB_COMPACT_TOKENS = 16000;

    /** 子代理压缩时保留几条原文。 */
    private static final int SUB_KEEP_RECENT = 4;

    /** 只读模式的 system。 */
    private static final String READ_ONLY_SYSTEM = """
            你是一个调研助手。只能用只读工具查资料——你没有写文件的工具。

            做完之后用简洁的中文给出结论：
            - 直接说结论，不要复述过程
            - 涉及数字、文件路径、代码位置时给具体值
            - 查不到就说查不到，不要编
            """;

    /** 可读写的 system。 */
    private static final String FULL_SYSTEM = """
            你是一个独立的执行者。可以读代码、改文件、跑只读命令。

            工作方式：
            - 找东西先用 fs_glob / fs_grep 缩小范围，别一上来就读整个文件
            - 读文件用 offset/limit 分段，不要一次读完几千行
            - 改文件用 fs_write；写之前先把原内容读出来，别凭印象覆盖

            做完之后用简洁的中文汇报：做了什么、改了哪些文件、结果如何。
            不要复述过程，也不要贴大段代码。
            """;

    private final ChatModel model;
    private final Workspace workspace;
    private final int maxRounds;
    private final LoopListener listener;

    /**
     * 只读模式。默认 false（可以读写）。
     * <p>
     * 打开后子代理只能看不能改——适合"纯调研"场景，也适合你还没完全信任它的时候。
     */
    private boolean readOnly;

    /** 人工审批器。子代理要写文件时，同样会问你一句。 */
    private Approver approver;

    /**
     * 额外工具来源（目前用来注入 MCP 工具）。
     * <p>
     * 用 Supplier 而不是 List：子代理每次任务都会重建工具集，MCP 的
     * tools/list_changed 刷新后，下一次任务就能拿到新工具。
     * 只读模式下不注入——MCP 工具的风险未知，不能绕过只读约束。
     */
    private Supplier<List<Tool>> extraTools = List::of;

    public SubAgentTool(ChatModel model, Workspace workspace) {
        this(model, workspace, DEFAULT_MAX_ROUNDS, LoopListener.NOOP);
    }

    public SubAgentTool(ChatModel model, Workspace workspace, int maxRounds, LoopListener listener) {
        if (model == null) {
            throw new IllegalArgumentException("model 不能为空");
        }
        this.model = model;
        this.workspace = workspace;
        this.maxRounds = maxRounds <= 0 ? DEFAULT_MAX_ROUNDS : maxRounds;
        this.listener = listener == null ? LoopListener.NOOP : listener;
    }

    /**
     * 子代理的工具集。
     * <p>
     * <b>永远不注册 {@code task} 自己</b>——否则一个请求能派生无数个 agent。
     * 这是唯一一条不能松的约束：给不给写权限是策略问题，防递归是正确性问题。
     */
    private ToolRegistry buildTools() {
        ToolRegistry registry = new ToolRegistry()
                .register(new FsReadTool(workspace))
                .register(new FsGlobTool(workspace))
                .register(new FsGrepTool(workspace))
                .register(new RetryingTool(new WebFetchTool()))
                .register(new RunCommandTool(workspace))
                .register(new GetTimeTool())
                .register(new CalculatorTool());

        if (!readOnly) {
            registry.register(new FsWriteTool(workspace));
            registry.register(new FsEditTool(workspace));
            for (Tool tool : extraTools.get()) {
                registry.register(tool);
            }
        }
        return registry;
    }

    /** 只读模式：子代理只能看不能改。 */
    public SubAgentTool readOnly(boolean on) {
        this.readOnly = on;
        return this;
    }

    /** 额外工具来源；只在非只读模式下注入。 */
    public SubAgentTool extraTools(Supplier<List<Tool>> supplier) {
        this.extraTools = supplier == null ? List::of : supplier;
        return this;
    }

    /**
     * 挂上审批器。子代理在后台跑，但它的写操作同样要过你这道闸——
     * 不然"派个子代理去改代码"就成了绕过审批的后门。
     */
    public SubAgentTool approver(Approver approver) {
        this.approver = approver;
        return this;
    }

    /**
     * 标 MEDIUM：子代理本身不改东西，但它拿着写文件的工具。
     * "自主模式"下派子代理不问，可它内部的写操作照样会被自己的 registry 拦下。
     */
    @Override
    public Risk risk(Map<String, Object> arguments) {
        return Risk.MEDIUM;
    }

    @Override
    public String name() {
        return "task";
    }

    @Override
    public String description() {
        return "派一个独立的子代理去完成一个自包含的任务。它有自己的上下文，只把结果带回来。"
                + "适合'要读很多文件才能完成'的活——调研、统计、批量重构、改多个文件。"
                + "这样你的主上下文不会被源码细节塞满。简单的单文件读取不要用它，直接 fs_read 更快。"
                + "注意：子代理看不到你现在的对话，任务和背景都得靠参数传过去。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("prompt", "交给子代理的任务描述。它看不到当前对话，所以必须自包含："
                        + "把要找什么、看哪些文件、要回答什么都说清楚", true)
                .string("context", "可选。从当前对话里挑出跟这个任务相关的背景——用户的要求、"
                        + "已确认的事实、约束条件（比如'答案用中文''只读不要改文件'）。"
                        + "子代理看不到我们的对话，这段是它唯一的背景来源。", false)
                .build();
    }

    @Override
    public String execute(Map<String, Object> args) {
        String prompt = Args.require(args, "prompt");
        String context = Args.str(args, "context", "");

        // 把背景和任务分开写，子代理更容易分清"什么是已知的、什么是要做的"
        String fullPrompt = context.isBlank()
                ? prompt
                : "【背景】\n" + context.strip() + "\n\n【任务】\n" + prompt;

        ToolRegistry subTools = buildTools();
        if (approver != null) {
            subTools.approver(approver);
        }

        AgentLoop sub = new AgentLoop(model, subTools, maxRounds, delta -> { }, listener)
                .system(readOnly ? READ_ONLY_SYSTEM : FULL_SYSTEM)
                .compactor(new Compactor(model, SUB_COMPACT_TOKENS, SUB_KEEP_RECENT));

        String answer = sub.run(fullPrompt);

        // 把"这次调研花了多少"一并带回去，主代理（和你）能看见子代理的代价
        int messages = sub.history().size();
        int tokens = TokenEstimator.estimate(sub.history());
        return answer + "\n\n（子代理用了 " + messages + " 条消息，约 " + tokens + " token，"
                + "这些细节不会进入你的上下文）";
    }
}
