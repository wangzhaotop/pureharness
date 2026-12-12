import { Activity } from "lucide-react";
import type { AssistantTurn, McpStatus, TodoItem } from "../types";
import { formatClock, formatElapsed, summarizeTool } from "../lib";
import { TodoPanel } from "./TodoPanel";

interface SignalPanelProps {
  tokenEstimate: number;
  contextWindow: number;
  threshold: number;
  sessionId: string | null;
  activeTurn: AssistantTurn | null;
  now: number;
  mcp: McpStatus | null;
  onThresholdChange: (percent: number) => void;
  /** 当前会话的计划，由 App 轮询后传进来 */
  todos?: TodoItem[];
  todosLoading?: boolean;
  todosError?: string | null;
}

function EventRow({
  time,
  text,
  tone = "muted",
}: {
  time: string;
  text: string;
  tone?: "muted" | "live" | "success" | "danger";
}) {
  return (
    <div className={`signal-event tone-${tone}`}>
      <span className="signal-event-dot" />
      <div>
        <div className="signal-event-time mono">{time}</div>
        <div className="signal-event-text">{text}</div>
      </div>
    </div>
  );
}

const THRESHOLD_OPTIONS = [50, 60, 70, 75, 80, 85, 90];

export function SignalPanel({
  tokenEstimate,
  contextWindow,
  threshold,
  sessionId,
  activeTurn,
  now,
  mcp,
  onThresholdChange,
  todos = [],
  todosLoading = false,
  todosError = null,
}: SignalPanelProps) {
  const percent = contextWindow > 0
    ? Math.min(100, (tokenEstimate / contextWindow) * 100)
    : 0;
  const percentLabel = percent <= 0
    ? "0%"
    : percent < 1
      ? `${percent.toFixed(1)}%`
      : `${Math.round(percent)}%`;
  const thresholdPercent = contextWindow > 0
    ? Math.max(1, Math.round((threshold / contextWindow) * 100))
    : 80;
  const thresholdOptions = THRESHOLD_OPTIONS.includes(thresholdPercent)
    ? THRESHOLD_OPTIONS
    : [...THRESHOLD_OPTIONS, thresholdPercent].sort((a, b) => a - b);
  const live = activeTurn?.status === "streaming" || activeTurn?.status === "waiting";
  const waiting = activeTurn?.status === "waiting";
  const elapsed = activeTurn?.startedAt ? now - activeTurn.startedAt : 0;

  return (
    <aside className="signal-panel">
      <div className="signal-head">
        <div className="signal-title">
          <span className={`status-dot ${live ? "is-live" : ""}`} />
          信号面板
        </div>
        <span className="signal-state mono">{live ? (waiting ? "HELD" : "LIVE") : "STANDBY"}</span>
      </div>

      <div className="signal-body">
        <div className="signal-summary">
          <div
            className="token-ring"
            style={{
              background: `conic-gradient(var(--primary) 0deg ${percent * 3.6}deg, var(--raised) ${percent * 3.6}deg 360deg)`,
            }}
          >
            <div className="token-ring-inner">
              <strong>{percentLabel}</strong>
              <span className="mono">context</span>
            </div>
          </div>
          <div className="signal-status">
            <div className="signal-status-title">
              {waiting ? "等待批准" : activeTurn?.status === "streaming" ? "正在执行" : activeTurn ? "已就绪" : "还没有运行"}
            </div>
            <div className="signal-status-meta mono">
              {activeTurn ? activeTurn.startedAt > 0 ? `${formatElapsed(elapsed)} · 第 ${activeTurn.round} 轮` : `历史会话 · 第 ${activeTurn.round} 轮` : "等待第一条任务"}
            </div>
            <div className="signal-status-note">
              {waiting
                ? "模型停在审批之前，批准后会继续同一条历史。"
                : activeTurn?.status === "streaming"
                  ? "工具结果回来后，回答会继续流式生成。"
                  : "轮次、工具调用和 token 会在这里形成连续记录。"}
            </div>
          </div>
        </div>

        {/* 计划：状态区下方，按 进行中 / 待办 / 已完成 分段 */}
        <TodoPanel todos={todos} loading={todosLoading} error={todosError} />

        <div className="signal-threshold-row">
          <span className="muted">自动压缩</span>
          <span className="signal-threshold-control">
            <select
              className="threshold-select"
              value={thresholdPercent}
              onChange={(event) => onThresholdChange(Number(event.target.value))}
              title={`当前阈值 ${Math.round(threshold).toLocaleString("en-US")} tokens`}
            >
              {thresholdOptions.map((option) => (
                <option key={option} value={option}>{option}%</option>
              ))}
            </select>
            <span className="muted">达到时压缩</span>
          </span>
        </div>

        {/* 真实用量：服务端返回的 usage，不是本地估算。跑完才有。 */}
        {activeTurn?.usage ? (
          <div className="signal-token-line">
            <span className="muted">本次运行</span>
            <span className="mono">
              {activeTurn.usage.totalTokens.toLocaleString("en-US")}
              <span className="muted">
                {" "}· 入 {activeTurn.usage.promptTokens.toLocaleString("en-US")} / 出{" "}
                {activeTurn.usage.completionTokens.toLocaleString("en-US")}
              </span>
            </span>
          </div>
        ) : null}

        <div className="signal-events">
          <div className="signal-events-head">
            <span>事件轨</span>
            <span className="mono">{activeTurn ? activeTurn.tools.length + activeTurn.events.length : 0} events</span>
          </div>

          {activeTurn ? (
            <>
              {activeTurn.tools.map((tool) => (
                <EventRow
                  key={tool.id}
                  time={tool.startedAt ? formatClock(tool.startedAt) : "历史"}
                  text={`${tool.name} ${tool.status === "running" ? "运行中" : summarizeTool(tool)}`}
                  tone={tool.status === "running" ? "live" : tool.status === "error" ? "danger" : "success"}
                />
              ))}
              {activeTurn.events.map((event, index) => (
                <EventRow key={`event-${index}`} time="系统" text={event.text} tone="muted" />
              ))}
              {activeTurn.tools.length === 0 && activeTurn.events.length === 0 ? (
                <EventRow time="--:--" text="等待模型响应" tone="live" />
              ) : null}
            </>
          ) : (
            <div className="signal-empty">
              <Activity size={18} />
              <span>还没有运行记录</span>
              <p>发送第一条任务后，事件会实时出现在这里。</p>
            </div>
          )}
        </div>

        <div className="signal-mcp">
          <div className="signal-events-head">
            <span>MCP 服务器</span>
            <span className="mono">{mcp?.servers.length ?? 0} servers</span>
          </div>
          {!mcp || !mcp.configured ? (
            <div className="mcp-empty">
              未配置 MCP。在工作区放一个 <span className="mono">mcp.json</span>，就能把外部系统接进来。
            </div>
          ) : mcp.servers.length === 0 ? (
            <div className="mcp-empty">mcp.json 里没有启用的 server。</div>
          ) : (
            mcp.servers.map((server) => (
              <div className="mcp-server" key={server.name}>
                <div className="mcp-server-head">
                  <span className={`status-dot ${server.connected ? "is-live" : ""}`} />
                  <span>{server.name}</span>
                  <span className="mono">
                    {server.transport}
                    {server.oauth ? " · oauth" : ""}
                    {server.sampling ? " · sampling" : ""}
                    {server.toolLoading === "lazy" ? " · lazy" : ""}
                  </span>
                </div>
                <div className="mcp-server-meta mono">
                  {server.connected
                    ? `${server.tools.length} tools · ${server.resources} resources · ${server.prompts} prompts`
                    : server.error || "未连接"}
                </div>
                {server.connected && server.tools.length > 0 ? (
                  <div className="mcp-tools">
                    {server.tools.slice(0, 6).map((tool) => (
                      <span key={tool}>{tool}</span>
                    ))}
                    {server.tools.length > 6 ? <span className="more">+{server.tools.length - 6}</span> : null}
                  </div>
                ) : null}
              </div>
            ))
          )}
        </div>
      </div>

      <div className="signal-foot">
        <span>压缩阈值 {thresholdPercent}% · {Math.round(threshold).toLocaleString("en-US")} tokens</span>
        <span className="mono">{sessionId ?? "no session"}</span>
      </div>
    </aside>
  );
}
