import { useMemo, useState } from "react";
import {
  ChevronRight,
  Folder,
  FolderPlus,
  MessageSquare,
  MoreHorizontal,
  Pin,
  Plus,
  Trash2,
} from "lucide-react";
import type { SessionSummary, WorkspaceProject, WorkspaceResponse } from "../types";

interface WorkspaceTreeProps {
  /** GET /api/workspace 的结果；null 表示还在加载 */
  workspace: WorkspaceResponse | null;
  activeId: string | null;
  /** 搜索关键词：同时匹配项目名和会话标题 */
  query: string;
  /** 切换项目中：项目行不可点，避免连点切到一半 */
  busy: boolean;
  /** 当前展开着「更多」菜单的会话 id，由 Sidebar 持有（菜单是 portal） */
  menuFor: string | null;
  onSelect: (session: SessionSummary) => void;
  onOpenProject: (id: string) => void;
  onNewChat: () => void;
  onNewProject: () => void;
  onDelete: (id: string) => void;
  onToggleMenu: (session: SessionSummary, button: HTMLButtonElement) => void;
}

/**
 * 侧边栏的相对时间：17m / 2h / 6d / 1w。
 * <p>
 * 刻意不做「今天 / 昨天」这种中文标签——树状列表里每行右侧只有 2~3 个字符的位置，
 * 缩写比日期更省地方，也更好扫读。
 */
function formatRelative(timestamp: number): string {
  const diff = Date.now() - timestamp;
  if (!Number.isFinite(timestamp) || diff < 0) return "";
  if (diff < 60_000) return "刚刚";
  const minutes = Math.floor(diff / 60_000);
  if (minutes < 60) return `${minutes}m`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return `${hours}h`;
  const days = Math.floor(hours / 24);
  if (days < 7) return `${days}d`;
  const weeks = Math.floor(days / 7);
  if (weeks < 5) return `${weeks}w`;
  const months = Math.floor(days / 30);
  if (months < 12) return `${months}mo`;
  return `${Math.floor(days / 365)}y`;
}

function matches(text: string | null | undefined, keyword: string): boolean {
  if (!keyword) return true;
  return (text ?? "").toLowerCase().includes(keyword);
}

/** 一行会话：标题 + 相对时间 + 置顶标记 + hover 才出现的更多/删除。 */
function SessionRow({
  session,
  active,
  menuOpen,
  onSelect,
  onDelete,
  onToggleMenu,
}: {
  session: SessionSummary;
  active: boolean;
  menuOpen: boolean;
  onSelect: (session: SessionSummary) => void;
  onDelete: (id: string) => void;
  onToggleMenu: (session: SessionSummary, button: HTMLButtonElement) => void;
}) {
  return (
    <div
      className={`ws-session ${active ? "active" : ""} ${session.pinned ? "is-pinned" : ""}`}
    >
      <button
        className="ws-session-select"
        aria-current={active ? "true" : undefined}
        title={session.title}
        onClick={() => onSelect(session)}
      >
        {session.pinned ? (
          <span className="ws-session-pin" role="img" aria-label="已置顶" title="已置顶">
            <Pin size={10} fill="currentColor" aria-hidden="true" />
          </span>
        ) : null}
        <span className="ws-session-title">{session.title}</span>
        <span className="ws-session-time">{formatRelative(session.updatedAt)}</span>
      </button>
      <div className="ws-session-actions">
        <button
          className={`ws-session-more ${menuOpen ? "is-open" : ""}`}
          title="更多操作"
          aria-label={`更多操作 ${session.title}`}
          aria-haspopup="menu"
          aria-expanded={menuOpen}
          onClick={(event) => {
            event.stopPropagation();
            onToggleMenu(session, event.currentTarget);
          }}
        >
          <MoreHorizontal size={13} />
        </button>
        <button
          className="ws-session-delete"
          title="删除会话"
          aria-label={`删除会话 ${session.title}`}
          onClick={(event) => {
            event.stopPropagation();
            onDelete(session.id);
          }}
        >
          <Trash2 size={12} />
        </button>
      </div>
    </div>
  );
}

/**
 * Codex 式「项目空间」树：项目分组 + 项目下嵌套会话 + 独立的「对话」分区。
 * <p>
 * 组件只管渲染和展开状态；切换项目、打开会话、重命名/置顶/导出/删除都通过 props
 * 交回 App，保持单一数据源（workspace）。
 */
export function WorkspaceTree({
  workspace,
  activeId,
  query,
  busy,
  menuFor,
  onSelect,
  onOpenProject,
  onNewChat,
  onNewProject,
  onDelete,
  onToggleMenu,
}: WorkspaceTreeProps) {
  const keyword = query.trim().toLowerCase();
  // 记录「被手动收起」的项目，而不是「被展开」的：默认全展开更像 Codex 的初始形态，
  // 也不用担心新项目没进集合就默认收起。
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());

  const projects = useMemo(() => {
    const list: WorkspaceProject[] = workspace?.projects ?? [];
    const rows = list.map((project) => {
      const nameHit =
        matches(project.name, keyword) || matches(project.rootPath, keyword);
      const sessions = nameHit
        ? project.sessions
        : project.sessions.filter((session) => matches(session.title, keyword));
      return { project, sessions, visible: nameHit || sessions.length > 0 };
    });
    // 没在搜索时，空项目也要显示——它可能是用户刚建的、准备放会话的
    return keyword ? rows.filter((row) => row.visible) : rows;
  }, [workspace, keyword]);

  const chats = useMemo(() => {
    const list = workspace?.chats ?? [];
    return keyword ? list.filter((chat) => matches(chat.title, keyword)) : list;
  }, [workspace, keyword]);

  const totalSessions = useMemo(() => {
    const projectSessions = (workspace?.projects ?? []).reduce(
      (sum, project) => sum + project.sessions.length,
      0,
    );
    return projectSessions + (workspace?.chats ?? []).length;
  }, [workspace]);

  function toggleCollapsed(id: string) {
    setCollapsed((previous) => {
      const next = new Set(previous);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function pickProject(project: WorkspaceProject) {
    // 点项目名 = 切到这个项目（并展开），已经在当前项目上就只是展开一下
    setCollapsed((previous) => {
      if (!previous.has(project.id)) return previous;
      const next = new Set(previous);
      next.delete(project.id);
      return next;
    });
    if (project.id === workspace?.activeProjectId || busy) return;
    onOpenProject(project.id);
  }

  const loaded = workspace !== null;
  const nothingAtAll = loaded && projects.length === 0 && chats.length === 0;
  const nothingMatched =
    loaded && keyword.length > 0 && projects.length === 0 && chats.length === 0;

  return (
    <nav className="ws-tree" aria-label="项目空间">
      <div className="ws-scroll">
        <div className="ws-section-head">
          <span className="ws-section-label">项目</span>
          <span className="ws-section-count">{projects.length}</span>
        </div>

        {nothingAtAll ? (
          <div className="ws-empty">还没有项目和会话，先添加一个项目吧</div>
        ) : nothingMatched ? (
          <div className="ws-empty">没有匹配的项目或会话</div>
        ) : null}

        {projects.map(({ project, sessions }) => {
          const isActiveProject = project.id === workspace?.activeProjectId;
          // 搜索时强制展开，否则命中的会话藏在收起的项目里等于没搜到
          const expanded = keyword.length > 0 || !collapsed.has(project.id);
          return (
            <div
              className={`ws-project ${isActiveProject ? "is-active" : ""}`}
              key={project.id}
            >
              <div className="ws-project-row">
                <button
                  className={`ws-project-toggle ${expanded ? "is-open" : ""}`}
                  aria-label={expanded ? `收起 ${project.name}` : `展开 ${project.name}`}
                  aria-expanded={expanded}
                  onClick={() => toggleCollapsed(project.id)}
                >
                  <ChevronRight size={12} />
                </button>
                <button
                  className="ws-project-select"
                  title={`${project.name}\n${project.rootPath}`}
                  aria-current={isActiveProject ? "true" : undefined}
                  disabled={busy}
                  onClick={() => pickProject(project)}
                >
                  <Folder size={13} className="ws-project-icon" aria-hidden="true" />
                  <span className="ws-project-name">{project.name}</span>
                  <span className="ws-project-count">{sessions.length}</span>
                </button>
              </div>
              {expanded ? (
                <div className="ws-project-sessions">
                  {sessions.length === 0 ? (
                    <div className="ws-project-empty">还没有会话</div>
                  ) : (
                    sessions.map((session) => (
                      <SessionRow
                        key={session.id}
                        session={session}
                        active={session.id === activeId}
                        menuOpen={menuFor === session.id}
                        onSelect={onSelect}
                        onDelete={onDelete}
                        onToggleMenu={onToggleMenu}
                      />
                    ))
                  )}
                </div>
              ) : null}
            </div>
          );
        })}

        <div className="ws-section-head ws-section-chats">
          <span className="ws-section-label">
            <MessageSquare size={11} aria-hidden="true" />
            对话
          </span>
          <button
            className="ws-section-add"
            title="新对话（不属于任何项目）"
            aria-label="新对话（不属于任何项目）"
            onClick={onNewChat}
          >
            <Plus size={12} />
          </button>
        </div>

        {chats.length === 0 ? (
          <div className="ws-empty ws-empty-chats">没有项目归属的对话会出现在这里</div>
        ) : (
          <div className="ws-chat-list">
            {chats.map((chat) => (
              <SessionRow
                key={chat.id}
                session={chat}
                active={chat.id === activeId}
                menuOpen={menuFor === chat.id}
                onSelect={onSelect}
                onDelete={onDelete}
                onToggleMenu={onToggleMenu}
              />
            ))}
          </div>
        )}
      </div>

      {/* 底部固定：添加项目 + 项目数/会话总数，和截图里的位置一致 */}
      <div className="ws-foot">
        <button className="ws-add-project" onClick={onNewProject} disabled={busy}>
          <FolderPlus size={13} className="ws-add-icon" />
          <span>添加项目</span>
        </button>
        <span className="ws-tally" title={`${projects.length} 个项目 · ${totalSessions} 个会话`}>
          {projects.length} / {totalSessions}
        </span>
      </div>
    </nav>
  );
}
