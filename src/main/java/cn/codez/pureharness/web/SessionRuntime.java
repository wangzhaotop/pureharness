package cn.codez.pureharness.web;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.ApprovalMode;
import cn.codez.pureharness.core.Compactor;
import cn.codez.pureharness.core.ContextReport;
import cn.codez.pureharness.core.LoopListener;
import cn.codez.pureharness.core.ProjectMemory;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.TokenEstimator;
import cn.codez.pureharness.core.Tool;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.skills.SkillRegistry;
import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.FsEditTool;
import cn.codez.pureharness.core.tools.FsGlobTool;
import cn.codez.pureharness.core.tools.FsGrepTool;
import cn.codez.pureharness.core.tools.FsReadTool;
import cn.codez.pureharness.core.tools.FsWriteTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.core.tools.RetryingTool;
import cn.codez.pureharness.core.tools.RunCommandTool;
import cn.codez.pureharness.core.tools.SubAgentTool;
import cn.codez.pureharness.core.tools.TodoTool;
import cn.codez.pureharness.core.tools.WebFetchTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ModelConfig;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.mcp.McpManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一个会话的运行时：会话历史 + 独立的工具注册表 + 一个 AgentLoop。
 * <p>
 * 每个会话单独一份 ToolRegistry，是因为 "本次会话都允许" 的 alwaysAllowed 是会话级状态；
 * model、workspace 这些无状态的东西由 WebServer 共享。
 */
final class SessionRuntime {

    final Session session;
    final ToolRegistry tools;
    final AgentLoop agent;
    final AtomicBoolean running = new AtomicBoolean(false);

    private final SessionStore store;
    private final SkillRegistry skills;
    private final ProjectMemory memory;
    private final Compactor compactor;

    SessionRuntime(Session session, ChatModel model, Workspace workspace, SessionStore store,
                   WebApprover approver, ApprovalMode mode, McpManager mcp, SkillRegistry skills,
                   ProjectMemory memory, int compactThreshold) {
        this.session = session;
        this.store = store;
        this.skills = skills;
        this.memory = memory;
        ensureSystem();

        this.tools = new ToolRegistry()
                .approver(approver)
                .mode(mode)
                .register(new GetTimeTool())
                .register(new CalculatorTool())
                .register(new FsReadTool(workspace))
                .register(new FsGlobTool(workspace))
                .register(new FsGrepTool(workspace))
                .register(new FsWriteTool(workspace))
                .register(new FsEditTool(workspace))
                // 只读网络工具才套重试：抓网页再试一次等价，写文件和跑命令不等价
                .register(new RetryingTool(new WebFetchTool()))
                .register(new RunCommandTool(workspace))
                // 计划清单绑到 session：模型写的待办要跟着会话走，刷新页面还在
                .register(new TodoTool(session))
                .register(new SubAgentTool(model, workspace, 6, LoopListener.NOOP)
                        .approver(approver)
                        .extraTools(() -> {
                            List<Tool> extra = new ArrayList<>(mcp.tools());
                            extra.addAll(skills.tools());
                            return extra;
                        }));

        // 技能加载器：L1 清单在 system，L2/L3 由模型按需调 skill_view / skill_read
        skills.tools().forEach(this.tools::register);

        // MCP 工具按会话投影进来；tools/list_changed 时 McpManager 会刷新所有挂过的注册表
        mcp.attach(this.tools);

        this.compactor = new Compactor(model, compactThreshold,
                cn.codez.pureharness.llm.ModelConfig.compactKeepRecent());
        this.agent = new AgentLoop(model, tools, 10,
                delta -> emit("message.delta", Map.of("text", delta)),
                new WebLoopListener())
                .onReasoning(delta -> emit("reasoning.delta", Map.of("text", delta)))
                .compactor(compactor);

        this.agent.history().addAll(session.history());
    }

    /**
     * 保证 history 第一条是当前该用的 system 提示。
     * <p>
     * 老会话也要看到新的技能清单和 {@code AGENTS.md}——所以已有的 system 是
     * **替换**而不是跳过。system 是稳定前缀，每次 runtime 创建时换一次，
     * 代价是一轮 cache miss，换来的是"改了 AGENTS.md 重进会话就生效"。
     */
    private void ensureSystem() {
        List<Message> history = session.history();
        String system = WebPrompts.system(skills, memory);
        if (history.isEmpty()) {
            history.add(Message.system(system));
        } else if (!Message.SYSTEM.equals(history.get(0).role())) {
            history.add(0, Message.system(system));
        } else {
            // system 是稳定前缀，但 AGENTS.md / 技能清单可能变了；每次运行前刷新一次
            history.set(0, Message.system(system));
        }
    }

    /** 每次发消息前重读 AGENTS.md / 技能清单，保证新改的项目规则不用重启即可生效。 */
    void refreshSystem() {
        ensureSystem();
    }

    void setMode(ApprovalMode mode) {
        tools.mode(mode);
    }

    /** 运行中调整压缩阈值，下一轮生效。 */
    void setCompactThreshold(int tokens) {
        compactor.setMaxTokens(tokens);
    }

    /**
     * 手动压缩一次。调用方要先确保这个会话没有 run 在跑——
     * 压缩会改写 history，和正在进行的轮次抢同一个 list。
     */
    Map<String, Object> compactNow() {
        List<Message> history = agent.history();
        int beforeMessages = history.size();
        int beforeTokens = TokenEstimator.estimate(history);
        List<Message> compacted = compactor.compact(history);
        // 先算出来再替换：失败时 compactor.compact 会抛，history 一个字都不动
        history.clear();
        history.addAll(compacted);
        save();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("beforeMessages", beforeMessages);
        result.put("afterMessages", history.size());
        result.put("beforeTokens", beforeTokens);
        result.put("afterTokens", TokenEstimator.estimate(history));
        return result;
    }

    int tokenEstimate() {
        return TokenEstimator.estimate(agent.history());
    }

    /** /api/sessions/{id}/context 的数据源。 */
    ContextReport contextReport() {
        return ContextReport.of(
                agent.history(),
                tools.schemas(),
                skills.promptSection(),
                agent.lastUsage(),
                ModelConfig.contextWindow(),
                compactor.maxTokens());
    }

    void save() {
        session.history().clear();
        session.history().addAll(agent.history());
        store.save(session);
    }

    private static void emit(String event, Object data) {
        RunContext context = WebApprover.CURRENT.get();
        if (context != null) {
            context.emit(event, data);
        }
    }

    /** 把 LoopListener 的回调原样翻译成 SSE 事件。 */
    private final class WebLoopListener implements LoopListener {

        @Override
        public void onRound(int round, int historySize) {
            emit("round.start", Map.of(
                    "round", round,
                    "historySize", historySize,
                    "tokenEstimate", tokenEstimate()
            ));
        }

        @Override
        public void onToolCall(ToolCall call) {
            emit("tool.call", Map.of(
                    "id", safe(call.id()),
                    "name", safe(call.name()),
                    "arguments", safe(call.arguments()),
                    "startedAt", System.currentTimeMillis()
            ));
        }

        @Override
        public void onToolResult(ToolCall call, String result) {
            String text = result == null ? "" : result;
            boolean isError = text.startsWith("错误：") || text.startsWith("用户拒绝");
            emit("tool.result", Map.of(
                    "id", safe(call.id()),
                    "name", safe(call.name()),
                    "content", text,
                    "isError", isError,
                    "finishedAt", System.currentTimeMillis()
            ));
        }

        @Override
        public void onCompact(int before, int after) {
            emit("compact", Map.of("before", before, "after", after));
        }

        @Override
        public void onCompactFailed(String reason) {
            emit("compact.failed", Map.of("reason", safe(reason)));
        }

        @Override
        public void onTruncate(int before, int after) {
            emit("truncate", Map.of("before", before, "after", after));
        }

        private String safe(String value) {
            return value == null ? "" : value;
        }
    }
}
