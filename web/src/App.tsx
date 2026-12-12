import { useEffect, useRef, useState } from "react";
import type {
  AgentEventPayload,
  AssistantTurn,
  ChatItem,
  Config,
  McpStatus,
  PendingApproval,
  SessionSummary,
  Theme,
  TurnStatus,
  UserItem,
} from "./types";
import { api, streamMessage } from "./api";
import { historyToItems, nextMode } from "./lib";
import { Composer } from "./components/Composer";
import { EmptyState } from "./components/EmptyState";
import { MessageList } from "./components/MessageList";
import { Sidebar } from "./components/Sidebar";
import { SignalPanel } from "./components/SignalPanel";
import { Topbar } from "./components/Topbar";

const THEME_KEY = "pureharness-theme";

function readTheme(): Theme {
  const stored = window.localStorage.getItem(THEME_KEY);
  return stored === "dark" ? "dark" : "light";
}

let idSeed = 0;
function nextId(prefix: string): string {
  idSeed += 1;
  return `${prefix}-${Date.now()}-${idSeed}`;
}

export default function App() {
  const [theme, setTheme] = useState<Theme>(readTheme);
  const [config, setConfig] = useState<Config | null>(null);
  const [mcpStatus, setMcpStatus] = useState<McpStatus | null>(null);
  const [sessions, setSessions] = useState<SessionSummary[]>([]);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [items, setItems] = useState<ChatItem[]>([]);
  const [input, setInput] = useState("");
  const [running, setRunning] = useState(false);
  const [runId, setRunId] = useState<string | null>(null);
  const [pendingApproval, setPendingApproval] = useState<PendingApproval | null>(null);
  const [approvalBusy, setApprovalBusy] = useState(false);
  const [tokenEstimate, setTokenEstimate] = useState(0);
  const [now, setNow] = useState(Date.now());
  const [error, setError] = useState<string | null>(null);
  const [showInspector, setShowInspector] = useState(() => window.innerWidth >= 1280);
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const abortRef = useRef<AbortController | null>(null);
  const chatRef = useRef<HTMLDivElement>(null);

  const activeSession = sessions.find((session) => session.id === activeId) ?? null;
  const lastAssistant = [...items].reverse().find((item) => item.kind === "assistant") as
    | AssistantTurn
    | undefined;
  const pendingTurn = pendingApproval
    ? ([...items].reverse().find((item) => item.kind === "assistant" && item.approval) as
        | AssistantTurn
        | undefined)
    : undefined;
  const liveTurn = pendingTurn ?? lastAssistant ?? null;
  const status: TurnStatus | "idle" = pendingApproval
    ? "waiting"
    : running
      ? "streaming"
      : lastAssistant?.status ?? "idle";
  const round = liveTurn?.round ?? 0;
  const startedAt = liveTurn?.startedAt || now;
  const threshold = config?.compactThreshold ?? 32000;
  const messageCount = activeSession?.messageCount ?? items.filter((item) => item.kind === "user").length;

  useEffect(() => {
    document.documentElement.dataset.theme = theme;
    window.localStorage.setItem(THEME_KEY, theme);
    document
      .querySelector('meta[name="theme-color"]')
      ?.setAttribute("content", theme === "dark" ? "#0c0d0f" : "#f3f2ed");
  }, [theme]);

  useEffect(() => {
    if (!running && !pendingApproval) return;
    const timer = window.setInterval(() => setNow(Date.now()), 200);
    return () => window.clearInterval(timer);
  }, [running, pendingApproval]);

  // MCP 状态面板：启动拉一次，之后每 15 秒刷新，服务器挂了能看见
  useEffect(() => {
    let alive = true;
    const load = () => {
      api
        .mcp()
        .then((next) => {
          if (alive) setMcpStatus(next);
        })
        .catch(() => {
          // MCP 没配置或接口不可用，不影响主界面
        });
    };
    load();
    const timer = window.setInterval(load, 15000);
    return () => {
      alive = false;
      window.clearInterval(timer);
    };
  }, []);

  useEffect(() => {
    void (async () => {
      try {
        const [nextConfig, nextSessions] = await Promise.all([api.config(), api.sessions()]);
        setConfig(nextConfig);
        setSessions(nextSessions);
        if (nextSessions.length > 0) {
          await openSession(nextSessions[0].id);
        }
      } catch (cause) {
        setError(cause instanceof Error ? cause.message : "无法连接服务端");
      }
    })();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const node = chatRef.current;
    if (!node) return;
    node.scrollTop = node.scrollHeight;
  }, [items, pendingApproval]);

  async function refreshSessions() {
    try {
      const next = await api.sessions();
      setSessions(next);
      return next;
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法读取会话列表");
      return sessions;
    }
  }

  async function openSession(id: string) {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再切换会话。");
      return;
    }
    try {
      const detail = await api.session(id);
      setActiveId(id);
      setItems(historyToItems(detail.messages));
      setTokenEstimate(detail.tokenEstimate);
      setPendingApproval(null);
      setRunning(false);
      setRunId(null);
      setError(null);
      setSidebarOpen(false);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法读取会话");
    }
  }

  async function newSession() {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再新建会话。");
      return;
    }
    try {
      const detail = await api.createSession();
      setActiveId(detail.id);
      setItems([]);
      setTokenEstimate(0);
      setPendingApproval(null);
      setError(null);
      setSidebarOpen(false);
      await refreshSessions();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法创建会话");
    }
  }

  async function cycleMode() {
    if (!config) return;
    try {
      const next = await api.setMode(nextMode(config.approvalMode));
      setConfig(next);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法切换审批档位");
    }
  }

  function patchTurn(id: string, update: (turn: AssistantTurn) => AssistantTurn) {
    setItems((previous) =>
      previous.map((item) => (item.kind === "assistant" && item.id === id ? update(item) : item)),
    );
  }

  async function send() {
    const text = input.trim();
    if (!text || running || pendingApproval) return;

    let sessionId = activeId;
    if (!sessionId) {
      try {
        const detail = await api.createSession();
        sessionId = detail.id;
        setActiveId(detail.id);
        setSessions((previous) => [detail, ...previous]);
      } catch (cause) {
        setError(cause instanceof Error ? cause.message : "无法创建会话");
        return;
      }
    }

    const userItem: UserItem = {
      kind: "user",
      id: nextId("user"),
      content: text,
      time: Date.now(),
    };
    const turn: AssistantTurn = {
      kind: "assistant",
      id: nextId("turn"),
      round: 1,
      content: "",
      reasoning: "",
      tools: [],
      events: [],
      status: "streaming",
      startedAt: Date.now(),
    };

    setItems((previous) => [...previous, userItem, turn]);
    setSessions((previous) =>
      previous.map((session) =>
        session.id === sessionId
          ? {
              ...session,
              title: session.title === "新会话" ? text.slice(0, 32) : session.title,
              messageCount: session.messageCount + 2,
            }
          : session,
      ),
    );
    setInput("");
    setError(null);
    setRunning(true);
    setNow(Date.now());
    setPendingApproval(null);

    const controller = new AbortController();
    abortRef.current = controller;

    const onEvent = (event: string, data: AgentEventPayload) => {
      switch (event) {
        case "run.start":
          if (data.runId) setRunId(data.runId);
          if (typeof data.tokenEstimate === "number") setTokenEstimate(data.tokenEstimate);
          break;
        case "round.start":
          patchTurn(turn.id, (current) => ({
            ...current,
            round: typeof data.round === "number" ? data.round : current.round,
          }));
          if (typeof data.tokenEstimate === "number") setTokenEstimate(data.tokenEstimate);
          break;
        case "reasoning.delta":
          if (data.text) {
            patchTurn(turn.id, (current) => ({ ...current, reasoning: current.reasoning + data.text }));
          }
          break;
        case "message.delta":
          if (data.text) {
            patchTurn(turn.id, (current) => ({ ...current, content: current.content + data.text }));
          }
          break;
        case "tool.call":
          if (data.id && data.name) {
            patchTurn(turn.id, (current) => ({
              ...current,
              tools: [
                ...current.tools,
                {
                  id: String(data.id),
                  name: String(data.name),
                  args: String(data.arguments ?? ""),
                  status: "running",
                  startedAt: typeof data.startedAt === "number" ? data.startedAt : Date.now(),
                },
              ],
            }));
          }
          break;
        case "tool.result":
          if (data.id) {
            patchTurn(turn.id, (current) => ({
              ...current,
              tools: current.tools.map((tool) =>
                tool.id === String(data.id)
                  ? {
                      ...tool,
                      status: data.isError ? "error" : "success",
                      result: String(data.content ?? ""),
                      finishedAt: typeof data.finishedAt === "number" ? data.finishedAt : Date.now(),
                    }
                  : tool,
              ),
            }));
          }
          break;
        case "approval.request": {
          const approval: PendingApproval = {
            runId: String(data.runId ?? ""),
            approvalId: String(data.approvalId ?? ""),
            tool: String(data.tool ?? ""),
            args: String(data.arguments ?? "{}"),
            risk: String(data.risk ?? "HIGH"),
          };
          setPendingApproval(approval);
          patchTurn(turn.id, (current) => ({ ...current, status: "waiting", approval }));
          break;
        }
        case "approval.resolved":
          setPendingApproval(null);
          patchTurn(turn.id, (current) => ({ ...current, status: "streaming", approval: undefined }));
          break;
        case "compact":
          patchTurn(turn.id, (current) => ({
            ...current,
            events: [...current.events, { kind: "compact", text: `上下文压缩：${data.before} 条 → ${data.after} 条` }],
          }));
          break;
        case "compact.failed":
          patchTurn(turn.id, (current) => ({
            ...current,
            events: [...current.events, { kind: "compact-failed", text: `压缩失败，历史保持原样：${data.reason ?? ""}` }],
          }));
          break;
        case "truncate":
          patchTurn(turn.id, (current) => ({
            ...current,
            events: [...current.events, { kind: "truncate", text: `连续压缩失败，已强制截断：${data.before} 条 → ${data.after} 条` }],
          }));
          break;
        case "run.end":
          if (typeof data.tokenEstimate === "number") setTokenEstimate(data.tokenEstimate);
          patchTurn(turn.id, (current) => ({
            ...current,
            content: current.content || String(data.content ?? ""),
            status: "done",
            endedAt: Date.now(),
            startedAt: current.startedAt || Date.now(),
            usage: data.usage ?? current.usage,
          }));
          break;
        case "run.cancelled":
          patchTurn(turn.id, (current) => ({ ...current, status: "cancelled" }));
          break;
        case "error": {
          const message = String(data.message ?? "未知错误");
          patchTurn(turn.id, (current) => ({
            ...current,
            status: message.includes("已停止") ? "cancelled" : "error",
            error: message,
          }));
          break;
        }
        default:
          break;
      }
    };

    try {
      await streamMessage(sessionId, text, onEvent, controller.signal);
    } catch (cause) {
      if (cause instanceof DOMException && cause.name === "AbortError") {
        patchTurn(turn.id, (current) => ({ ...current, status: "cancelled" }));
      } else {
        patchTurn(turn.id, (current) => ({
          ...current,
          status: "error",
          error: cause instanceof Error ? cause.message : "请求失败",
        }));
      }
    } finally {
      abortRef.current = null;
      setRunning(false);
      setRunId(null);
      setPendingApproval(null);
      await refreshSessions();
    }
  }

  async function cancel() {
    if (!runId) return;
    try {
      await api.cancel(runId);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "取消失败");
    }
  }

  async function decide(approval: PendingApproval, decision: "allow" | "deny" | "always") {
    setApprovalBusy(true);
    try {
      await api.decide(approval.runId, approval.approvalId, decision);
      setPendingApproval(null);
      setItems((previous) =>
        previous.map((item) =>
          item.kind === "assistant" && item.approval
            ? { ...item, status: "streaming", approval: undefined }
            : item,
        ),
      );
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "审批提交失败");
    } finally {
      setApprovalBusy(false);
    }
  }

  function pickStarter(prompt: string) {
    setInput(prompt);
    window.setTimeout(() => document.querySelector<HTMLTextAreaElement>(".composer textarea")?.focus(), 0);
  }

  return (
    <div className={`app ${showInspector ? "" : "no-inspector"}`}>
      <Sidebar
        sessions={sessions}
        activeId={activeId}
        config={config}
        theme={theme}
        open={sidebarOpen}
        onClose={() => setSidebarOpen(false)}
        onSelect={openSession}
        onNew={newSession}
        onToggleTheme={() => setTheme((current) => (current === "light" ? "dark" : "light"))}
      />

      <main className="main">
        <Topbar
          title={activeSession?.title ?? "新会话"}
          sessionId={activeId}
          messageCount={messageCount}
          status={status}
          round={round}
          startedAt={startedAt}
          now={now}
          tokenEstimate={tokenEstimate}
          threshold={threshold}
          onMenu={() => setSidebarOpen(true)}
          onToggleInspector={() => setShowInspector((value) => !value)}
        />

        {error ? <div className="global-error">{error}</div> : null}

        <div className="chat-scroll" ref={chatRef}>
          {items.length === 0 ? (
            <EmptyState onPick={pickStarter} />
          ) : (
            <MessageList items={items} approvalBusy={approvalBusy} onDecision={decide} />
          )}
        </div>

        <Composer
          value={input}
          onChange={setInput}
          config={config}
          running={running}
          pendingApproval={Boolean(pendingApproval)}
          onSend={send}
          onCancel={cancel}
          onCycleMode={cycleMode}
        />
      </main>

      {showInspector ? (
        <SignalPanel
          tokenEstimate={tokenEstimate}
          threshold={threshold}
          sessionId={activeId}
          activeTurn={liveTurn}
          now={now}
          mcp={mcpStatus}
        />
      ) : null}
    </div>
  );
}
