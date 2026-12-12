import { useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  ArrowUp,
  Check,
  ChevronDown,
  Lock,
  Shield,
  ShieldCheck,
  Square,
  Unlock,
} from "lucide-react";
import type { ApprovalMode, Config } from "../types";
import { modeLabel } from "../lib";

interface ComposerProps {
  value: string;
  onChange: (value: string) => void;
  config: Config | null;
  running: boolean;
  pendingApproval: boolean;
  contextTokens: number;
  contextWindow: number;
  canCompact: boolean;
  onSend: () => void;
  onCancel: () => void;
  onSelectMode: (mode: ApprovalMode) => void;
  onSetCompactThreshold: (percent: number) => void;
  onCompact: () => Promise<string>;
}

const COMPACT_OPTIONS = [50, 60, 70, 75, 80, 85, 90];

const MODE_OPTIONS: Array<{
  value: ApprovalMode;
  label: string;
  hint: string;
  Icon: typeof ShieldCheck;
}> = [
  {
    value: "confirm",
    label: "变更前确认",
    hint: "读操作放行，命令和写操作都先问你",
    Icon: ShieldCheck,
  },
  {
    value: "auto",
    label: "自主模式",
    hint: "读和命令放行，只有写文件前问你",
    Icon: Shield,
  },
  {
    value: "full",
    label: "完全访问",
    hint: "全部放行，不再打断你（谨慎使用）",
    Icon: Unlock,
  },
];

export function Composer({
  value,
  onChange,
  config,
  running,
  pendingApproval,
  contextTokens,
  contextWindow,
  canCompact,
  onSend,
  onCancel,
  onSelectMode,
  onSetCompactThreshold,
  onCompact,
}: ComposerProps) {
  const ref = useRef<HTMLTextAreaElement>(null);
  const modeButtonRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const contextButtonRef = useRef<HTMLButtonElement>(null);
  const contextMenuRef = useRef<HTMLDivElement>(null);
  const [modeOpen, setModeOpen] = useState(false);
  const [menuPos, setMenuPos] = useState<{ left: number; bottom: number } | null>(null);
  const [contextOpen, setContextOpen] = useState(false);
  const [contextPos, setContextPos] = useState<{ left: number; bottom: number } | null>(null);
  const [compactState, setCompactState] = useState<"idle" | "running" | "done" | "error">("idle");
  const [compactMessage, setCompactMessage] = useState("");

  useEffect(() => {
    const textarea = ref.current;
    if (!textarea) return;
    textarea.style.height = "0px";
    textarea.style.height = `${Math.min(Math.max(textarea.scrollHeight, 24), 144)}px`;
  }, [value]);

  useEffect(() => {
    if (!modeOpen && !contextOpen) return;
    const closeOnOutside = (event: PointerEvent) => {
      const target = event.target as Node;
      const inMode = menuRef.current?.contains(target) || modeButtonRef.current?.contains(target);
      const inContext = contextMenuRef.current?.contains(target) || contextButtonRef.current?.contains(target);
      if (!inMode && !inContext) {
        setModeOpen(false);
        setContextOpen(false);
      }
    };
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setModeOpen(false);
        setContextOpen(false);
      }
    };
    const closeOnResize = () => {
      setModeOpen(false);
      setContextOpen(false);
    };
    document.addEventListener("pointerdown", closeOnOutside);
    document.addEventListener("keydown", closeOnEscape);
    window.addEventListener("resize", closeOnResize);
    return () => {
      document.removeEventListener("pointerdown", closeOnOutside);
      document.removeEventListener("keydown", closeOnEscape);
      window.removeEventListener("resize", closeOnResize);
    };
  }, [modeOpen, contextOpen]);

  function toggleModeMenu() {
    if (modeOpen) {
      setModeOpen(false);
      return;
    }
    const button = modeButtonRef.current;
    if (!button) return;
    const rect = button.getBoundingClientRect();
    const width = 258;
    setMenuPos({
      left: Math.max(8, Math.min(rect.left, window.innerWidth - width - 12)),
      bottom: window.innerHeight - rect.top + 8,
    });
    setContextOpen(false);
    setModeOpen(true);
  }

  function toggleContextMenu() {
    if (contextOpen) {
      setContextOpen(false);
      return;
    }
    const button = contextButtonRef.current;
    if (!button) return;
    const rect = button.getBoundingClientRect();
    const width = 248;
    setContextPos({
      left: Math.max(8, Math.min(rect.left, window.innerWidth - width - 12)),
      bottom: window.innerHeight - rect.top + 8,
    });
    setModeOpen(false);
    setContextOpen(true);
  }

  async function handleCompact() {
    if (compactState === "running" || !canCompact) return;
    setCompactState("running");
    setCompactMessage("");
    try {
      const message = await onCompact();
      setCompactMessage(message);
      setCompactState("done");
    } catch (cause) {
      setCompactMessage(cause instanceof Error ? cause.message : "压缩失败");
      setCompactState("error");
    }
  }

  const activeMode = config?.approvalMode ?? "confirm";
  const blocked = pendingApproval;
  const contextPercent = contextWindow > 0
    ? Math.min(100, (contextTokens / contextWindow) * 100)
    : 0;
  const contextPercentLabel = contextPercent <= 0
    ? "0%"
    : contextPercent < 1
      ? `${contextPercent.toFixed(1)}%`
      : `${Math.round(contextPercent)}%`;
  const compactThresholdPercent = contextWindow > 0 && config?.compactThreshold
    ? Math.max(1, Math.round((config.compactThreshold / contextWindow) * 100))
    : 80;
  const compactOptions = COMPACT_OPTIONS.includes(compactThresholdPercent)
    ? COMPACT_OPTIONS
    : [...COMPACT_OPTIONS, compactThresholdPercent].sort((a, b) => a - b);

  return (
    <>
      <div className="composer-wrap">
        <div className={`composer ${blocked ? "is-blocked" : ""} ${running ? "is-running" : ""}`}>
          <div className="composer-topline" />
          {running ? <div className="composer-scan"><span /></div> : null}
          {blocked ? (
            <div className="composer-blocked">
              <Lock size={14} />
              Agent 已暂停 · 等待你处理上面的审批
            </div>
          ) : (
            <textarea
              ref={ref}
              value={value}
              onChange={(event) => onChange(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === "Enter" && !event.shiftKey) {
                  event.preventDefault();
                  onSend();
                }
              }}
              placeholder="输入任务，或从上面挑一个开始…"
              rows={1}
              spellCheck={false}
            />
          )}
          <div className="composer-toolbar">
            <button
              ref={modeButtonRef}
              className={`composer-mode ${modeOpen ? "is-open" : ""}`}
              onClick={toggleModeMenu}
              title="选择审批档位"
              aria-haspopup="menu"
              aria-expanded={modeOpen}
            >
              <ShieldCheck size={14} />
              {config ? modeLabel(config.approvalMode) : "变更前确认"}
              <ChevronDown size={12} className="composer-mode-chevron" />
            </button>
            <span className="toolbar-rule" />
            <div className="composer-model">
              <span className={`status-dot ${config?.mock ? "is-mock" : "is-live"}`} />
              {config?.model ?? "connecting"}
            </div>
            <button
              ref={contextButtonRef}
              className={`context-meter ${contextOpen ? "is-open" : ""}`}
              onClick={toggleContextMenu}
              title={`上下文 ${contextPercentLabel} · ${Math.round(contextTokens).toLocaleString("en-US")} / ${Math.round(contextWindow).toLocaleString("en-US")}`}
              aria-label="上下文用量"
              aria-haspopup="dialog"
              aria-expanded={contextOpen}
            >
              <span
                className="context-meter-ring"
                style={{
                  background: `conic-gradient(var(--primary) ${contextPercent * 3.6}deg, var(--line) 0deg)`,
                }}
              >
                <span className="context-meter-core" />
              </span>
            </button>
            <div className="composer-actions">
              <span className="composer-hint">⌘↵ 发送</span>
              {running ? (
                <button className="send-button stop" onClick={onCancel} aria-label="停止生成">
                  <Square size={12} fill="currentColor" />
                </button>
              ) : null}
              <button
                className="send-button"
                onClick={onSend}
                disabled={!value.trim() || running || blocked}
                aria-label="发送"
              >
                <ArrowUp size={15} />
              </button>
            </div>
          </div>
        </div>
        <div className="composer-foot">
          <span>Enter 发送 · Shift + Enter 换行</span>
          <span className="mono">≈ {(value.length / 1.6).toFixed(0)} tokens</span>
        </div>
      </div>

      {modeOpen && menuPos
        ? createPortal(
            <div
              ref={menuRef}
              className="mode-menu"
              role="menu"
              style={{ left: menuPos.left, bottom: menuPos.bottom }}
            >
              <div className="mode-menu-head">审批档位</div>
              {MODE_OPTIONS.map((option) => {
                const active = activeMode === option.value;
                return (
                  <button
                    key={option.value}
                    className={`mode-option ${active ? "is-active" : ""}`}
                    role="menuitemradio"
                    aria-checked={active}
                    onClick={() => {
                      onSelectMode(option.value);
                      setModeOpen(false);
                    }}
                  >
                    <span className="mode-option-icon"><option.Icon size={16} /></span>
                    <span className="mode-option-text">
                      <strong>{option.label}</strong>
                      <small>{option.hint}</small>
                    </span>
                    {active ? <Check size={14} className="mode-option-check" /> : null}
                  </button>
                );
              })}
            </div>,
            document.body,
          )
        : null}

      {contextOpen && contextPos
        ? createPortal(
            <div
              ref={contextMenuRef}
              className="context-menu"
              role="dialog"
              style={{ left: contextPos.left, bottom: contextPos.bottom }}
            >
              <div className="context-menu-head">
                <span>上下文</span>
                <span className="mono">{contextPercentLabel}</span>
              </div>
              <div className="context-menu-row">
                <span className="muted">已用</span>
                <span className="mono">
                  {Math.round(contextTokens).toLocaleString("en-US")} / {Math.round(contextWindow).toLocaleString("en-US")}
                </span>
              </div>
              <div className="context-menu-row">
                <span className="muted">自动压缩</span>
                <select
                  className="threshold-select"
                  value={compactThresholdPercent}
                  onChange={(event) => onSetCompactThreshold(Number(event.target.value))}
                >
                  {compactOptions.map((option) => (
                    <option key={option} value={option}>{option}%</option>
                  ))}
                </select>
              </div>
              <button
                className="context-compact-button"
                onClick={handleCompact}
                disabled={compactState === "running" || !canCompact}
              >
                {compactState === "running" ? "压缩中…" : "立即压缩"}
              </button>
              {compactMessage ? (
                <div className={`context-menu-note ${compactState === "error" ? "is-error" : ""}`}>
                  {compactMessage}
                </div>
              ) : null}
            </div>,
            document.body,
          )
        : null}
    </>
  );
}
