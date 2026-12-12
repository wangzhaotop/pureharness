package cn.codez.pureharness.web;

import cn.codez.pureharness.core.AgentLoop;
import cn.codez.pureharness.core.ApprovalMode;
import cn.codez.pureharness.core.Compactor;
import cn.codez.pureharness.core.LoopListener;
import cn.codez.pureharness.core.Session;
import cn.codez.pureharness.core.SessionStore;
import cn.codez.pureharness.core.TokenEstimator;
import cn.codez.pureharness.core.ToolRegistry;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.tools.CalculatorTool;
import cn.codez.pureharness.core.tools.FsEditTool;
import cn.codez.pureharness.core.tools.FsGlobTool;
import cn.codez.pureharness.core.tools.FsGrepTool;
import cn.codez.pureharness.core.tools.FsReadTool;
import cn.codez.pureharness.core.tools.FsWriteTool;
import cn.codez.pureharness.core.tools.GetTimeTool;
import cn.codez.pureharness.core.tools.RunCommandTool;
import cn.codez.pureharness.core.tools.SubAgentTool;
import cn.codez.pureharness.core.tools.WebFetchTool;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.ToolCall;
import cn.codez.pureharness.mcp.McpManager;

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

    SessionRuntime(Session session, ChatModel model, Workspace workspace, SessionStore store,
                   WebApprover approver, ApprovalMode mode, McpManager mcp) {
        this.session = session;
        this.store = store;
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
                .register(new WebFetchTool())
                .register(new RunCommandTool(workspace))
                .register(new SubAgentTool(model, workspace, 6, LoopListener.NOOP)
                        .approver(approver)
                        .extraTools(mcp::tools));

        // MCP 工具按会话投影进来；tools/list_changed 时 McpManager 会刷新所有挂过的注册表
        mcp.attach(this.tools);

        this.agent = new AgentLoop(model, tools, 10,
                delta -> emit("message.delta", Map.of("text", delta)),
                new WebLoopListener())
                .onReasoning(delta -> emit("reasoning.delta", Map.of("text", delta)))
                .compactor(new Compactor(model,
                        cn.codez.pureharness.llm.ModelConfig.compactThreshold(),
                        cn.codez.pureharness.llm.ModelConfig.compactKeepRecent()));

        this.agent.history().addAll(session.history());
    }

    private void ensureSystem() {
        List<Message> history = session.history();
        if (history.isEmpty()) {
            history.add(Message.system(WebPrompts.SYSTEM));
        } else if (!Message.SYSTEM.equals(history.get(0).role())) {
            history.add(0, Message.system(WebPrompts.SYSTEM));
        }
    }

    void setMode(ApprovalMode mode) {
        tools.mode(mode);
    }

    int tokenEstimate() {
        return TokenEstimator.estimate(agent.history());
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
