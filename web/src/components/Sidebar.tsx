import { useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  ChevronDown,
  Download,
  Moon,
  Pencil,
  Pin,
  PinOff,
  Plus,
  Search,
  Settings2,
  ShieldCheck,
  Sun,
} from "lucide-react";
import type { Config, SessionSummary, Theme, WorkspaceResponse } from "../types";
import { Logo } from "./Logo";
import { WorkspaceTree } from "./WorkspaceTree";

interface SidebarProps {
  /** GET /api/workspace：侧边栏唯一数据源（项目树 + 无项目对话） */
  workspace: WorkspaceResponse | null;
  activeId: string | null;
  config: Config | null;
  projectBusy: boolean;
  theme: Theme;
  open: boolean;
  onClose: () => void;
  /** 打开会话；projectId 与当前项目不同时由 App 先切项目 */
  onSelect: (session: SessionSummary) => void;
  onNew: () => void;
  /** 新对话：创建不属于任何项目的会话 */
  onNewChat: () => void;
  onDelete: (id: string) => void;
  onRename: (id: string, title: string) => void;
  onPin: (id: string, pinned: boolean) => void;
  onExport: (id: string) => void;
  onOpenProject: (id: string) => void;
  onNewProject: () => void;
  onOpenSettings: () => void;
  onToggleTheme: () => void;
}

const MENU_WIDTH = 172;

export function Sidebar({
  workspace,
  activeId,
  config,
  projectBusy,
  theme,
  open,
  onClose,
  onSelect,
  onNew,
  onNewChat,
  onDelete,
  onRename,
  onPin,
  onExport,
  onOpenProject,
  onNewProject,
  onOpenSettings,
  onToggleTheme,
}: SidebarProps) {
  const [query, setQuery] = useState("");
  const [menuFor, setMenuFor] = useState<string | null>(null);
  const [menuPos, setMenuPos] = useState<{ left: number; top: number } | null>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const menuButtonRef = useRef<HTMLButtonElement | null>(null);

  /** 树里的所有会话（项目下的 + 无项目对话），菜单和重命名都要按 id 查回原始 summary */
  const allSessions = useMemo(() => {
    if (!workspace) return [] as SessionSummary[];
    const nested = workspace.projects.flatMap((project) => project.sessions);
    return [...nested, ...workspace.chats];
  }, [workspace]);

  // 菜单是 portal + fixed 定位，所以要在滚动/尺寸变化时收起来，避免飘在错的位置
  useEffect(() => {
    if (!menuFor) return;
    const closeOnOutside = (event: PointerEvent) => {
      const target = event.target as Node;
      if (menuRef.current?.contains(target) || menuButtonRef.current?.contains(target)) return;
      setMenuFor(null);
    };
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === "Escape") setMenuFor(null);
    };
    const closeOnMove = () => setMenuFor(null);
    document.addEventListener("pointerdown", closeOnOutside);
    document.addEventListener("keydown", closeOnEscape);
    window.addEventListener("resize", closeOnMove);
    window.addEventListener("scroll", closeOnMove, true);
    return () => {
      document.removeEventListener("pointerdown", closeOnOutside);
      document.removeEventListener("keydown", closeOnEscape);
      window.removeEventListener("resize", closeOnMove);
      window.removeEventListener("scroll", closeOnMove, true);
    };
  }, [menuFor]);

  // 会话被删掉/重命名后菜单可能指向一个不存在的行
  useEffect(() => {
    if (menuFor && !allSessions.some((session) => session.id === menuFor)) setMenuFor(null);
  }, [menuFor, allSessions]);

  function toggleMenu(session: SessionSummary, button: HTMLButtonElement) {
    if (menuFor === session.id) {
      setMenuFor(null);
      return;
    }
    const rect = button.getBoundingClientRect();
    const estimatedHeight = 132;
    const left = Math.max(8, Math.min(rect.right - MENU_WIDTH, window.innerWidth - MENU_WIDTH - 8));
    const below = rect.bottom + 6;
    const top =
      below + estimatedHeight > window.innerHeight - 8
        ? Math.max(8, rect.top - estimatedHeight - 6)
        : below;
    menuButtonRef.current = button;
    setMenuPos({ left, top });
    setMenuFor(session.id);
  }

  function closeMenu() {
    setMenuFor(null);
  }

  function requestRename(session: SessionSummary) {
    closeMenu();
    const next = window.prompt("重命名会话", session.title);
    // 取消（null）或空白都当作放弃，避免把标题改成空串
    if (next === null) return;
    const title = next.trim();
    if (!title || title === session.title) return;
    onRename(session.id, title);
  }

  const menuSession = menuFor ? allSessions.find((session) => session.id === menuFor) ?? null : null;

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
            <button className="icon-button" aria-label="设置" title="设置" onClick={onOpenSettings}>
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
            placeholder="搜索项目或会话"
            aria-label="搜索项目或会话"
          />
          <kbd>/</kbd>
        </div>

        <WorkspaceTree
          workspace={workspace}
          activeId={activeId}
          query={query}
          busy={projectBusy}
          menuFor={menuFor}
          onSelect={(session) => {
            closeMenu();
            onSelect(session);
          }}
          onOpenProject={onOpenProject}
          onNewChat={onNewChat}
          onNewProject={onNewProject}
          onDelete={(id) => {
            closeMenu();
            onDelete(id);
          }}
          onToggleMenu={toggleMenu}
        />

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

      {menuSession && menuPos
        ? createPortal(
            <div
              ref={menuRef}
              className="session-menu"
              role="menu"
              style={{ left: menuPos.left, top: menuPos.top, width: MENU_WIDTH }}
            >
              <button
                className="session-menu-item"
                role="menuitem"
                onClick={() => requestRename(menuSession)}
              >
                <Pencil size={13} />
                重命名
              </button>
              <button
                className="session-menu-item"
                role="menuitem"
                onClick={() => {
                  closeMenu();
                  onPin(menuSession.id, !menuSession.pinned);
                }}
              >
                {menuSession.pinned ? <PinOff size={13} /> : <Pin size={13} />}
                {menuSession.pinned ? "取消置顶" : "置顶"}
              </button>
              <button
                className="session-menu-item"
                role="menuitem"
                onClick={() => {
                  closeMenu();
                  onExport(menuSession.id);
                }}
              >
                <Download size={13} />
                导出 Markdown
              </button>
            </div>,
            document.body,
          )
        : null}
    </>
  );
}
