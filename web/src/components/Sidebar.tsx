import { useMemo, useState } from "react";
import {
  ChevronDown,
  Moon,
  Plus,
  Search,
  Settings2,
  ShieldCheck,
  Sun,
} from "lucide-react";
import type { Config, SessionSummary, Theme } from "../types";
import { formatSessionTime } from "../lib";
import { Logo } from "./Logo";

interface SidebarProps {
  sessions: SessionSummary[];
  activeId: string | null;
  config: Config | null;
  theme: Theme;
  open: boolean;
  onClose: () => void;
  onSelect: (id: string) => void;
  onNew: () => void;
  onToggleTheme: () => void;
}

function dayLabel(timestamp: number): string {
  const date = new Date(timestamp);
  const now = new Date();
  const yesterday = new Date(now);
  yesterday.setDate(now.getDate() - 1);
  if (date.toDateString() === now.toDateString()) return "今天";
  if (date.toDateString() === yesterday.toDateString()) return "昨天";
  return "更早";
}

export function Sidebar({
  sessions,
  activeId,
  config,
  theme,
  open,
  onClose,
  onSelect,
  onNew,
  onToggleTheme,
}: SidebarProps) {
  const [query, setQuery] = useState("");

  const groups = useMemo(() => {
    const filtered = sessions.filter((session) =>
      session.title.toLowerCase().includes(query.trim().toLowerCase()),
    );
    const order = ["今天", "昨天", "更早"];
    const map = new Map<string, SessionSummary[]>();
    for (const session of filtered) {
      const label = dayLabel(session.updatedAt);
      if (!map.has(label)) map.set(label, []);
      map.get(label)!.push(session);
    }
    return order.filter((label) => map.has(label)).map((label) => ({ label, items: map.get(label)! }));
  }, [sessions, query]);

  return (
    <>
      {open ? <button className="sidebar-scrim" aria-label="关闭会话栏" onClick={onClose} /> : null}
      <aside className={`sidebar ${open ? "is-open" : ""}`}>
        <div className="sidebar-head">
          <div className="brand-row">
            <div className="brand">
              <Logo size={22} className="brand-mark" />
              <span>pureharness</span>
            </div>
            <button className="icon-button" aria-label="设置">
              <Settings2 size={16} />
            </button>
          </div>
          <button className="new-session" onClick={onNew}>
            <Plus size={15} className="accent-icon" />
            <span>新建会话</span>
            <kbd>⌘N</kbd>
          </button>
        </div>

        <div className="sidebar-search">
          <Search size={14} />
          <input
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            placeholder="搜索会话"
            aria-label="搜索会话"
          />
          <kbd>/</kbd>
        </div>

        <nav className="session-list" aria-label="会话列表">
          {groups.length === 0 ? (
            <div className="sidebar-empty">{sessions.length === 0 ? "还没有会话，新建一个吧" : "没有匹配的会话"}</div>
          ) : (
            groups.map((group) => (
              <div className="session-group" key={group.label}>
                <div className="session-group-label">{group.label}</div>
                {group.items.map((session) => (
                  <button
                    key={session.id}
                    className={`session-item ${session.id === activeId ? "active" : ""}`}
                    onClick={() => onSelect(session.id)}
                  >
                    <div className="session-title-row">
                      <span className="session-title">{session.title}</span>
                      {session.id === activeId ? <span className="session-dot" /> : null}
                    </div>
                    <div className="session-meta">
                      {formatSessionTime(session.updatedAt)} · {session.messageCount} 条
                    </div>
                  </button>
                ))}
              </div>
            ))
          )}
        </nav>

        <div className="sidebar-foot">
          <div className="model-chip">
            <span className={`status-dot ${config?.mock ? "is-mock" : "is-live"}`} />
            <span className="model-name">{config?.model ?? "连接中…"}</span>
            <span className="model-kind">{config?.mock ? "MOCK" : "API"}</span>
          </div>
          <button className="mode-row" onClick={onToggleTheme}>
            {theme === "light" ? <Moon size={15} /> : <Sun size={15} />}
            <span>{theme === "light" ? "切换到深色" : "切换到浅色"}</span>
            <ChevronDown size={14} className="mode-chevron" />
          </button>
          <div className="approval-row">
            <ShieldCheck size={15} className="accent-icon" />
            <span>{config ? (config.approvalMode === "auto" ? "自主模式" : config.approvalMode === "full" ? "完全访问" : "变更前确认") : "变更前确认"}</span>
          </div>
        </div>
      </aside>
    </>
  );
}
