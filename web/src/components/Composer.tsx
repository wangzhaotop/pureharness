import { useEffect, useRef } from "react";
import { ArrowUp, ChevronDown, Lock, ShieldCheck, Square } from "lucide-react";
import type { Config } from "../types";
import { modeLabel } from "../lib";

interface ComposerProps {
  value: string;
  onChange: (value: string) => void;
  config: Config | null;
  running: boolean;
  pendingApproval: boolean;
  onSend: () => void;
  onCancel: () => void;
  onCycleMode: () => void;
}

export function Composer({
  value,
  onChange,
  config,
  running,
  pendingApproval,
  onSend,
  onCancel,
  onCycleMode,
}: ComposerProps) {
  const ref = useRef<HTMLTextAreaElement>(null);

  useEffect(() => {
    const textarea = ref.current;
    if (!textarea) return;
    textarea.style.height = "0px";
    textarea.style.height = `${Math.min(Math.max(textarea.scrollHeight, 24), 144)}px`;
  }, [value]);

  const blocked = pendingApproval;

  return (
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
          <button className="composer-mode" onClick={onCycleMode} title="点击切换审批档位">
            <ShieldCheck size={14} />
            {config ? modeLabel(config.approvalMode) : "变更前确认"}
            <ChevronDown size={12} />
          </button>
          <span className="toolbar-rule" />
          <div className="composer-model">
            <span className={`status-dot ${config?.mock ? "is-mock" : "is-live"}`} />
            {config?.model ?? "connecting"}
          </div>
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
  );
}
