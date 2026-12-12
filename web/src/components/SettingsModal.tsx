import { useEffect, useRef, useState } from "react";
import {
  Check,
  ChartColumn,
  Cpu,
  FolderOpen,
  Gauge,
  Moon,
  NotebookText,
  Palette,
  PlugZap,
  Shield,
  ShieldCheck,
  SlidersHorizontal,
  Sparkles,
  Sun,
  Unlock,
  X,
} from "lucide-react";
import type { ApprovalMode, Config, McpStatus, Theme } from "../types";
import { McpPanel } from "./McpPanel";
import { MemoryPanel } from "./MemoryPanel";
import { SkillsPanel } from "./SkillsPanel";
import { UsagePanel } from "./UsagePanel";

export type SettingsTab = "general" | "skills" | "mcp" | "memory" | "usage";

interface SettingsModalProps {
  open: boolean;
  config: Config | null;
  theme: Theme;
  onClose: () => void;
  /** 抛错交给 modal 自己显示，不要落到全局错误条 */
  onSelectMode: (mode: ApprovalMode) => Promise<void>;
  onSetCompactThreshold: (percent: number) => Promise<void>;
  onThemeChange: (theme: Theme) => void;
  /** 各 tab 的面板按项目拉数据，切项目后要重新拉一次 */
  projectId?: string | null;
  /** 用量 tab 用它高亮当前会话 */
  sessionId?: string | null;
  /** App 已经有一份 MCP 状态，先拿它渲染，避免打开 tab 时闪空列表 */
  mcpStatus?: McpStatus | null;
  /** MCP 面板重连成功后同步给 App，信号面板跟着更新 */
  onMcpStatusChange?: (status: McpStatus) => void;
}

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

const THRESHOLD_OPTIONS = [50, 60, 70, 75, 80, 85, 90];

const TABS: Array<{ value: SettingsTab; label: string; Icon: typeof Cpu }> = [
  { value: "general", label: "常规", Icon: SlidersHorizontal },
  { value: "skills", label: "技能", Icon: Sparkles },
  { value: "mcp", label: "MCP", Icon: PlugZap },
  { value: "memory", label: "记忆", Icon: NotebookText },
  { value: "usage", label: "用量", Icon: ChartColumn },
];

const TAB_HINTS: Record<SettingsTab, string> = {
  general: "模型、工作区与运行偏好。改动会立即写回服务端。",
  skills: "项目 skills/ 目录扫出来的技能，改完文件点「重新加载」即可生效。",
  mcp: "mcp.json 里的 server 与连接状态，重连不用重启。",
  memory: "项目根目录的 AGENTS.md，会随每次请求注入上下文。",
  usage: "当前项目的 token 用量，按会话拆开看。",
};

function formatTokens(value: number): string {
  return Math.round(value).toLocaleString("en-US");
}

export function SettingsModal({
  open,
  config,
  theme,
  onClose,
  onSelectMode,
  onSetCompactThreshold,
  onThemeChange,
  projectId = null,
  sessionId = null,
  mcpStatus = null,
  onMcpStatusChange,
}: SettingsModalProps) {
  const [busy, setBusy] = useState<null | "mode" | "threshold">(null);
  const [error, setError] = useState<string | null>(null);
  // tab 是弹窗内部状态：切换只影响弹窗内容，主界面的对话/输入/运行现场都不动
  const [tab, setTab] = useState<SettingsTab>("general");
  const panelRef = useRef<HTMLDivElement>(null);
  const restoreFocusRef = useRef<HTMLElement | null>(null);
  // onClose 每次渲染都是新函数，用 ref 拿最新的，避免 effect 反复重跑把 error 清掉
  const closeRef = useRef(onClose);

  useEffect(() => {
    closeRef.current = onClose;
  }, [onClose]);

  useEffect(() => {
    if (!open) return;
    setError(null);
    setBusy(null);
    // 每次打开都回到常规 tab：其它 tab 的数据在进入时才拉，保证是新的
    setTab("general");
    restoreFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const focusTimer = window.setTimeout(() => panelRef.current?.focus(), 0);
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.stopPropagation();
        closeRef.current();
      }
    };
    document.addEventListener("keydown", onKeyDown);
    return () => {
      window.clearTimeout(focusTimer);
      document.removeEventListener("keydown", onKeyDown);
      restoreFocusRef.current?.focus?.();
      restoreFocusRef.current = null;
    };
  }, [open]);

  if (!open) return null;

  const contextWindow = config?.contextWindow ?? 0;
  const compactThreshold = config?.compactThreshold ?? 0;
  const thresholdPercent =
    contextWindow > 0
      ? Math.min(95, Math.max(1, Math.round((compactThreshold / contextWindow) * 100)))
      : 80;
  const thresholdOptions = THRESHOLD_OPTIONS.includes(thresholdPercent)
    ? THRESHOLD_OPTIONS
    : [...THRESHOLD_OPTIONS, thresholdPercent].sort((a, b) => a - b);
  const activeMode = config?.approvalMode ?? "confirm";

  async function pickMode(mode: ApprovalMode) {
    if (!config || mode === config.approvalMode || busy) return;
    setBusy("mode");
    setError(null);
    try {
      await onSelectMode(mode);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法切换审批档位");
    } finally {
      setBusy(null);
    }
  }

  async function pickThreshold(percent: number) {
    if (busy || percent === thresholdPercent) return;
    setBusy("threshold");
    setError(null);
    try {
      await onSetCompactThreshold(percent);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法调整压缩阈值");
    } finally {
      setBusy(null);
    }
  }

  return (
    <div
      className="settings-overlay"
      // 用 mousedown 起点判断：在面板里按下、拖到遮罩上松手不该关窗
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div
        className="settings-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="settings-title"
        tabIndex={-1}
        ref={panelRef}
      >
        <div className="settings-head">
          <div className="settings-head-text">
            <h2 id="settings-title">设置</h2>
            <p>{TAB_HINTS[tab]}</p>
          </div>
          <button className="icon-button" aria-label="关闭设置" onClick={onClose}>
            <X size={16} />
          </button>
        </div>

        <div className="settings-tabs" role="tablist" aria-label="设置分区">
          {TABS.map((option) => {
            const active = tab === option.value;
            return (
              <button
                key={option.value}
                className={`settings-tab ${active ? "is-active" : ""}`}
                role="tab"
                aria-selected={active}
                onClick={() => setTab(option.value)}
              >
                <option.Icon size={12} />
                {option.label}
              </button>
            );
          })}
        </div>

        <div className="settings-body">
          {error ? <div className="settings-error">{error}</div> : null}

          {tab === "general" ? (
            <>
              <section className="settings-section">
                <div className="settings-section-head">
                  <Cpu size={13} className="accent-icon" />
                  <span>模型与上下文</span>
                </div>
                <div className="settings-rows">
                  <div className="settings-row">
                    <span className="settings-key">模型</span>
                    <span className="settings-value mono">{config?.model ?? "连接中…"}</span>
                  </div>
                  {config?.modelDescription ? (
                    <div className="settings-row">
                      <span className="settings-key">说明</span>
                      <span className="settings-value settings-value-wrap">
                        {config.modelDescription}
                      </span>
                    </div>
                  ) : null}
                  <div className="settings-row">
                    <span className="settings-key">上下文窗口</span>
                    <span className="settings-value mono">
                      {contextWindow > 0 ? `${formatTokens(contextWindow)} tokens` : "—"}
                    </span>
                  </div>
                  <div className="settings-row">
                    <span className="settings-key">压缩阈值</span>
                    <span className="settings-value mono">
                      {compactThreshold > 0
                        ? `${thresholdPercent}% · ${formatTokens(compactThreshold)} tokens`
                        : "—"}
                    </span>
                  </div>
                  <div className="settings-row">
                    <span className="settings-key">压缩后保留</span>
                    <span className="settings-value mono">
                      {config ? `${config.compactKeepRecent} 条消息` : "—"}
                    </span>
                  </div>
                </div>
              </section>

              <section className="settings-section">
                <div className="settings-section-head">
                  <FolderOpen size={13} className="accent-icon" />
                  <span>工作区</span>
                </div>
                <div className="settings-rows">
                  <div className="settings-row">
                    <span className="settings-key">目录</span>
                    <span className="settings-value mono settings-value-wrap">
                      {config?.workspace || "—"}
                    </span>
                  </div>
                </div>
              </section>

              <section className="settings-section">
                <div className="settings-section-head">
                  <ShieldCheck size={13} className="accent-icon" />
                  <span>审批档位</span>
                  {busy === "mode" ? <span className="settings-busy mono">保存中…</span> : null}
                </div>
                <div className="settings-modes" role="radiogroup" aria-label="审批档位">
                  {MODE_OPTIONS.map((option) => {
                    const active = activeMode === option.value;
                    return (
                      <button
                        key={option.value}
                        className={`settings-mode ${active ? "is-active" : ""}`}
                        role="radio"
                        aria-checked={active}
                        disabled={!config || busy !== null}
                        onClick={() => void pickMode(option.value)}
                      >
                        <span className="settings-mode-icon">
                          <option.Icon size={15} />
                        </span>
                        <span className="settings-mode-text">
                          <strong>{option.label}</strong>
                          <small>{option.hint}</small>
                        </span>
                        {active ? <Check size={14} className="settings-mode-check" /> : null}
                      </button>
                    );
                  })}
                </div>
              </section>

              <section className="settings-section">
                <div className="settings-section-head">
                  <Gauge size={13} className="accent-icon" />
                  <span>自动压缩阈值</span>
                  {busy === "threshold" ? (
                    <span className="settings-busy mono">保存中…</span>
                  ) : null}
                </div>
                <div className="settings-segment" role="radiogroup" aria-label="自动压缩阈值">
                  {thresholdOptions.map((option) => {
                    const active = option === thresholdPercent;
                    return (
                      <button
                        key={option}
                        className={`settings-segment-item ${active ? "is-active" : ""}`}
                        role="radio"
                        aria-checked={active}
                        disabled={!config || busy !== null}
                        onClick={() => void pickThreshold(option)}
                      >
                        {option}%
                      </button>
                    );
                  })}
                </div>
                <p className="settings-note">
                  上下文用到 {thresholdPercent}%（约 {formatTokens(compactThreshold)} tokens）
                  时自动压缩历史。
                </p>
              </section>

              <section className="settings-section">
                <div className="settings-section-head">
                  <Palette size={13} className="accent-icon" />
                  <span>外观</span>
                </div>
                <div className="settings-segment" role="radiogroup" aria-label="主题">
                  <button
                    className={`settings-segment-item ${theme === "light" ? "is-active" : ""}`}
                    role="radio"
                    aria-checked={theme === "light"}
                    onClick={() => onThemeChange("light")}
                  >
                    <Sun size={12} />
                    浅色
                  </button>
                  <button
                    className={`settings-segment-item ${theme === "dark" ? "is-active" : ""}`}
                    role="radio"
                    aria-checked={theme === "dark"}
                    onClick={() => onThemeChange("dark")}
                  >
                    <Moon size={12} />
                    深色
                  </button>
                </div>
              </section>
            </>
          ) : null}

          {tab === "skills" ? (
            <SkillsPanel projectId={projectId} />
          ) : null}

          {tab === "mcp" ? (
            <McpPanel
              projectId={projectId}
              initial={mcpStatus}
              onStatusChange={onMcpStatusChange}
            />
          ) : null}

          {tab === "memory" ? (
            <MemoryPanel projectId={projectId} />
          ) : null}

          {tab === "usage" ? (
            <UsagePanel projectId={projectId} sessionId={sessionId} />
          ) : null}
        </div>

        <div className="settings-foot">
          <span className="settings-foot-hint">Esc 或点击遮罩关闭</span>
          <button className="button primary" onClick={onClose}>
            完成
          </button>
        </div>
      </div>
    </div>
  );
}
