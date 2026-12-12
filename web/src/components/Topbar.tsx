import { Activity, Menu } from "lucide-react";
import type { TurnStatus } from "../types";
import { formatElapsed } from "../lib";

interface TopbarProps {
  title: string;
  sessionId: string | null;
  messageCount: number;
  status: TurnStatus | "idle";
  round: number;
  startedAt: number;
  now: number;
  tokenEstimate: number;
  contextWindow: number;
  onMenu: () => void;
  onToggleInspector: () => void;
}

function shortWindow(value: number): string {
  if (value >= 1_000_000) return `${(value / 1_000_000).toFixed(1)}M`;
  return `${Math.round(value / 1000)}k`;
}

export function Topbar({
  title,
  sessionId,
  messageCount,
  status,
  round,
  startedAt,
  now,
  tokenEstimate,
  contextWindow,
  onMenu,
  onToggleInspector,
}: TopbarProps) {
  const live = status !== "idle" && status !== "done" && status !== "error" && status !== "cancelled";
  const label =
    status === "waiting"
      ? "HELD · APPROVAL"
      : status === "streaming"
        ? `LIVE · ROUND ${String(round).padStart(2, "0")} · ${formatElapsed(now - startedAt)}`
        : status === "error"
          ? "ERROR"
          : status === "cancelled"
            ? "STOPPED"
            : "READY";
  return (
    <header className="topbar">
      <button className="icon-button menu-button" aria-label="打开会话栏" onClick={onMenu}>
        <Menu size={18} />
      </button>
      <div className="topbar-title">
        <h1>{title || "新会话"}</h1>
        <div className="topbar-meta">
          {sessionId ?? "未保存"} / {messageCount} 条消息 · ≈ {(tokenEstimate / 1000).toFixed(1)}k
        </div>
      </div>
      <div className="topbar-right">
        <div className={`live-status ${live ? "is-live" : ""}`}>
          <span className="status-dot" />
          <span>{label}</span>
        </div>
        {live ? (
          <div className="waveform" aria-hidden="true">
            {[3, 6, 10, 5, 12, 8, 4, 9, 6].map((height, index) => (
              <span key={index} style={{ height: `${height}px`, animationDelay: `${index * 80}ms` }} />
            ))}
          </div>
        ) : null}
        <div className="token-chip" title="当前上下文估算 / 模型上下文窗口">
          <span>{Math.round(tokenEstimate).toLocaleString("en-US")}</span>
          <span className="token-divider">/ {shortWindow(contextWindow)}</span>
        </div>
        <button className="icon-button" aria-label="切换运行面板" onClick={onToggleInspector}>
          <Activity size={17} />
        </button>
      </div>
    </header>
  );
}
