import { useEffect, useMemo, useRef, useState } from "react";
import type {
  AgentEventPayload,
  ApprovalMode,
  AssistantTurn,
  ChatItem,
  Config,
  ContextReport,
  McpStatus,
  PendingApproval,
  Project,
  SessionSummary,
  Theme,
  TodoItem,
  TurnStatus,
  UserItem,
  WorkspaceResponse,
} from "./types";
import { api, streamMessage } from "./api";
import { historyToItems } from "./lib";
import { Composer } from "./components/Composer";
import { EmptyState } from "./components/EmptyState";
import { MessageList } from "./components/MessageList";
import { ProjectModal } from "./components/ProjectModal";
import { SettingsModal } from "./components/SettingsModal";
import { Sidebar } from "./components/Sidebar";
import { SignalPanel } from "./components/SignalPanel";
import { Topbar } from "./components/Topbar";

const THEME_KEY = "pureharness-theme";

function readTheme(): Theme {
  const stored = window.localStorage.getItem(THEME_KEY);
  return stored === "dark" ? "dark" : "light";
}

/**
 * `/api/projects` 不可用时（老后端）用 config 里的当前项目兜底，
 * 至少让侧边栏能显示出「现在是哪个项目」。
 */
function projectsFromConfig(config: Config | null): Project[] {
  if (!config?.projectId) return [];
  return [
    {
      id: config.projectId,
      name: config.projectName ?? config.projectId,
      rootPath: config.projectRoot ?? config.workspace,
      createdAt: 0,
      lastOpenedAt: 0,
    },
  ];
}

/**
 * 老后端没有 `/api/workspace`：用「项目列表 + 当前项目会话」拼出等价的树。
 * <p>
 * 老后端没有「无项目会话」这个概念，所以 chats 只能是空数组——这正好对应
 * 树里「对话」分区为空的样子，不需要特殊分支。
 */
function workspaceFromLegacy(
  projects: Project[],
  activeProjectId: string | null,
  sessions: SessionSummary[],
): WorkspaceResponse {
  const active = activeProjectId || projects[0]?.id || "default";
  return {
    activeProjectId: active,
    projects: projects.map((project) => ({
      ...project,
      sessions: project.id === active ? sessions : [],
    })),
    chats: [],
  };
}

/** 列表是「置顶优先 + 时间倒序」，但这里要的是真的最近用过的那个 */
function mostRecent(sessions: SessionSummary[]): SessionSummary | null {
  return sessions.reduce<SessionSummary | null>(
    (best, item) => (!best || item.updatedAt > best.updatedAt ? item : best),
    null,
  );
}

/** 导出的 markdown 走 Blob + 临时 <a download>，不经过服务端静态目录 */
function downloadBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = filename;
  anchor.rel = "noopener";
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 0);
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
  const [contextReport, setContextReport] = useState<ContextReport | null>(null);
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
  // 信号面板默认收起；需要时从顶栏的脉冲按钮展开
  const [showInspector, setShowInspector] = useState(false);
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);
  // 项目列表不再单独存一份：侧边栏直接读 workspace.projects，
  // 避免「树刷新了但项目列表还是旧的」这类双数据源问题。
  // 当前项目以 workspace.activeProjectId 为准，config 里的 projectId 只是回显
  const [activeProjectId, setActiveProjectId] = useState<string | null>(null);
  // 侧边栏的数据源：项目树 + 无项目对话，一次请求拿全
  const [workspace, setWorkspace] = useState<WorkspaceResponse | null>(null);
  const [projectBusy, setProjectBusy] = useState(false);
  const [projectModalOpen, setProjectModalOpen] = useState(false);
  // 当前会话的计划：只在面板可见时轮询，错误就地显示在 TodoPanel 里
  const [todos, setTodos] = useState<TodoItem[]>([]);
  const [todosLoading, setTodosLoading] = useState(false);
  const [todosError, setTodosError] = useState<string | null>(null);
  const abortRef = useRef<AbortController | null>(null);
  const chatRef = useRef<HTMLDivElement>(null);

  // 侧边栏里能看到的全部会话（项目下的 + 无项目对话）。用它查标题、判归属，
  // 就不必依赖「sessions 只含当前项目」这条老约束了。
  const knownSessions = useMemo<SessionSummary[]>(() => {
    if (!workspace) return sessions;
    const nested = workspace.projects.flatMap((project) => project.sessions);
    return [...nested, ...workspace.chats];
  }, [workspace, sessions]);

  const activeSession =
    knownSessions.find((session) => session.id === activeId) ??
    sessions.find((session) => session.id === activeId) ??
    null;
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
  const contextWindow = config?.contextWindow ?? contextReport?.windowTokens ?? 128000;
  const messageCount = activeSession?.messageCount ?? items.filter((item) => item.kind === "user").length;
  // 空会话没有发过任何消息，上下文显示 0；发了消息后优先用完整请求估算（含工具 schema）
  const contextTokens = items.length === 0 && messageCount === 0
    ? 0
    : Math.max(tokenEstimate, contextReport?.usedTokens ?? 0);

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

  // 上下文拆解：切换会话、每轮跑完后各拉一次
  useEffect(() => {
    if (!activeId) {
      setContextReport(null);
      return;
    }
    let alive = true;
    api
      .context(activeId)
      .then((next) => {
        if (alive) setContextReport(next);
      })
      .catch(() => {
        if (alive) setContextReport(null);
      });
    return () => {
      alive = false;
    };
  }, [activeId, running]);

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

  /**
   * 计划（TODO）：切会话时拉一次，跑任务期间持续轮询，跑完再补一次。
   * <p>
   * 轮询而不是走 SSE，是因为计划可能被工具在任意一轮改写，前端没有可靠的
   * 「计划变了」信号；拉一个很轻的接口比在流里加事件更稳。
   */
  useEffect(() => {
    if (!activeId) {
      setTodos([]);
      setTodosError(null);
      setTodosLoading(false);
      return;
    }
    let alive = true;
    let first = true;
    const load = () => {
      if (first) setTodosLoading(true);
      api
        .todos(activeId)
        .then((next) => {
          if (!alive) return;
          setTodos(next.todos ?? []);
          setTodosError(null);
        })
        .catch((cause: unknown) => {
          if (!alive) return;
          setTodosError(cause instanceof Error ? cause.message : "无法读取计划");
        })
        .finally(() => {
          if (!alive) return;
          first = false;
          setTodosLoading(false);
        });
    };
    load();
    // 只有跑任务时才轮询；空闲时计划不会变，白白打接口
    const timer = running ? window.setInterval(load, 2500) : null;
    return () => {
      alive = false;
      if (timer !== null) window.clearInterval(timer);
    };
  }, [activeId, running]);

  useEffect(() => {
    void (async () => {
      // 三件事互不依赖，并行拉；项目接口单独 catch，后端还没上也不该拦住主界面
      const [configResult, sessionsResult, workspaceResult] = await Promise.allSettled([
        api.config(),
        api.sessions(),
        api.workspace(),
      ]);
      if (configResult.status === "rejected" && sessionsResult.status === "rejected") {
        const cause = configResult.reason as unknown;
        setError(cause instanceof Error ? cause.message : "无法连接服务端");
        return;
      }
      const nextConfig = configResult.status === "fulfilled" ? configResult.value : null;
      const nextSessions = sessionsResult.status === "fulfilled" ? sessionsResult.value : [];
      if (nextConfig) setConfig(nextConfig);
      setSessions(nextSessions);

      let first: SessionSummary | null = null;
      if (workspaceResult.status === "fulfilled") {
        applyWorkspace(workspaceResult.value);
        // 树里「当前项目」的会话才是这个项目的，用它挑首个会话
        const active =
          workspaceResult.value.projects.find(
            (project) => project.id === workspaceResult.value.activeProjectId,
          ) ?? null;
        first = mostRecent(active?.sessions ?? nextSessions) ?? mostRecent(nextSessions);
      } else {
        // 老后端没有 /api/workspace：退回 projects + sessions 拼一棵等价的树
        const [projectsResult] = await Promise.allSettled([api.projects()]);
        const legacyProjects =
          projectsResult.status === "fulfilled"
            ? projectsResult.value.projects
            : projectsFromConfig(nextConfig);
        const legacyActive =
          projectsResult.status === "fulfilled"
            ? projectsResult.value.activeProjectId || nextConfig?.projectId || null
            : legacyProjects[0]?.id ?? null;
        applyWorkspace(workspaceFromLegacy(legacyProjects, legacyActive, nextSessions));
        first = mostRecent(nextSessions);
      }

      if (first) {
        // 首个会话就是当前项目的，不用再切项目
        await openSession(first.id, { keepProject: true });
      }
    })();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const node = chatRef.current;
    if (!node) return;
    node.scrollTop = node.scrollHeight;
  }, [items, pendingApproval]);

  /**
   * 把 /api/workspace 的结果灌进各处状态。
   * <p>
   * 侧边栏树、项目列表、当前项目、当前项目会话四处都从这一个响应推导，
   * 保证它们永远描述同一时刻，不会出现「树里已经删了、sessions 里还在」。
   */
  function applyWorkspace(next: WorkspaceResponse) {
    setWorkspace(next);
    if (next.activeProjectId) setActiveProjectId(next.activeProjectId);
    // 当前项目的会话仍然单独存一份：顶栏标题、删除后接哪个会话等都按它算
    const active = next.projects.find((project) => project.id === next.activeProjectId);
    if (active) setSessions(active.sessions);
  }

  /**
   * 刷新侧边栏树。失败时退回 /api/projects + /api/sessions 拼一棵等价的树，
   * 这样老后端（或接口一时抽风）也不会把侧边栏清空。
   */
  async function refreshWorkspace(): Promise<WorkspaceResponse | null> {
    try {
      const next = await api.workspace();
      applyWorkspace(next);
      return next;
    } catch {
      // 落到下面的老接口兜底，不把错误抛给调用方——刷新失败不该打断正在做的事
    }
    const [projectsResult, sessionsResult] = await Promise.allSettled([
      api.projects(),
      api.sessions(),
    ]);
    const nextSessions = sessionsResult.status === "fulfilled" ? sessionsResult.value : sessions;
    const legacyProjects =
      projectsResult.status === "fulfilled"
        ? projectsResult.value.projects
        : projectsFromConfig(config);
    const legacyActive =
      projectsResult.status === "fulfilled"
        ? projectsResult.value.activeProjectId || config?.projectId || null
        : legacyProjects[0]?.id ?? null;
    const next = workspaceFromLegacy(legacyProjects, legacyActive, nextSessions);
    applyWorkspace(next);
    return next;
  }

  /** 会话有增删改之后刷新树，并把当前项目的会话列表交回去给调用方用 */
  async function refreshSessions(): Promise<SessionSummary[]> {
    const next = await refreshWorkspace();
    if (!next) {
      setError("无法读取会话列表");
      return sessions;
    }
    return (
      next.projects.find((project) => project.id === next.activeProjectId)?.sessions ?? []
    );
  }

  /** MCP 是按项目根目录配的，切项目后要重新拉一次，不能等 15 秒轮询 */
  function refreshMcp() {
    void api
      .mcp()
      .then(setMcpStatus)
      .catch(() => {
        // 新项目没配 MCP 属于正常情况
      });
  }

  /** 切项目 / 新建项目后要丢掉上一个项目的对话现场，否则会串会话 */
  function clearConversation() {
    setActiveId(null);
    setItems([]);
    setTokenEstimate(0);
    setContextReport(null);
    setPendingApproval(null);
    setRunId(null);
    setRunning(false);
  }

  /**
   * 项目已经切好之后统一收尾：刷新 config + 侧边栏树，清空对话现场，
   * 再打开该项目最近的会话；没有会话就停在新会话状态。
   * <p>
   * `autoOpen: false` 用于「点某个会话顺带切项目」——那种情况调用方自己知道要开哪个会话，
   * 不能再按「最近」自动开一个。
   */
  async function afterProjectActivated(
    projectId: string,
    knownConfig?: Config,
    options?: { autoOpen?: boolean },
  ) {
    const autoOpen = options?.autoOpen ?? true;
    setActiveProjectId(projectId);
    const [nextConfig, nextWorkspace] = await Promise.all([
      knownConfig ? Promise.resolve(knownConfig) : api.config(),
      refreshWorkspace(),
    ]);
    setConfig(nextConfig);
    clearConversation();
    refreshMcp();
    if (!autoOpen) return;
    const sessionsOfProject =
      nextWorkspace?.projects.find((project) => project.id === projectId)?.sessions ?? [];
    const recent = mostRecent(sessionsOfProject);
    if (recent) {
      await openSession(recent.id, { keepProject: true });
    } else {
      setSidebarOpen(false);
    }
  }

  async function switchProject(id: string) {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再切换项目。");
      return;
    }
    if (id === activeProjectId || projectBusy) return;
    setProjectBusy(true);
    try {
      const nextConfig = await api.openProject(id);
      await afterProjectActivated(id, nextConfig);
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法切换项目");
    } finally {
      setProjectBusy(false);
    }
  }

  /**
   * 新建项目。创建失败要抛回弹窗就地显示；创建成功后的刷新失败只落到全局错误条，
   * 否则用户会看到一个「创建失败」但项目其实已经建好了的弹窗。
   */
  async function createProject(name: string, rootPath: string) {
    // 正在跑的回合用的是旧项目的工作区，这时候切根目录会把它拆掉
    if (running || pendingApproval) {
      throw new Error("当前有任务正在运行（或等待审批），先处理完再新建项目。");
    }
    const result = await api.createProject(name, rootPath);
    // 契约写的是「列表/配置」，两种形状都认：列表看 activeProjectId，Config 看 projectId
    const isList = "projects" in result;
    const newId = isList ? result.activeProjectId : result.projectId ?? null;
    setProjectModalOpen(false);
    setProjectBusy(true);
    try {
      // 创建即打开，所以直接按新项目收尾；没拿到 id 就退回刷新项目列表
      if (newId) {
        await afterProjectActivated(newId, isList ? undefined : result);
      }
      await refreshWorkspace();
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "项目已创建，但刷新会话失败");
    } finally {
      setProjectBusy(false);
    }
  }

  /**
   * 打开会话。会话可能属于另一个项目（甚至是「无项目」的对话），
   * 所以先按 projectId 切项目再拉详情，否则工具、skills、工作区会跟侧边栏对不上。
   */
  async function openSession(target: SessionSummary | string, options?: { keepProject?: boolean }) {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再切换会话。");
      return;
    }
    const id = typeof target === "string" ? target : target.id;
    const summary =
      typeof target === "string"
        ? knownSessions.find((session) => session.id === target) ??
          sessions.find((session) => session.id === target) ??
          null
        : target;
    const projectId = summary?.projectId ?? null;
    const needsSwitch =
      !options?.keepProject &&
      Boolean(projectId) &&
      projectId !== activeProjectId &&
      !projectBusy;
    try {
      if (needsSwitch && projectId) {
        setProjectBusy(true);
        try {
          const nextConfig = await api.openProject(projectId);
          // 只切项目，会话由下面这段自己开，避免多开一个「最近的会话」
          await afterProjectActivated(projectId, nextConfig, { autoOpen: false });
        } finally {
          setProjectBusy(false);
        }
      }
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

  /** 新建会话：归当前项目（body 留空，服务端按 activeProjectId 落） */
  async function newSession() {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再新建会话。");
      return;
    }
    if (projectBusy) {
      setError("正在切换项目，稍等一下再新建会话。");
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

  /** 新对话：创建不属于任何项目的会话（body 显式带 projectId: null） */
  async function newChat() {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再新建对话。");
      return;
    }
    if (projectBusy) {
      setError("正在切换项目，稍等一下再新建对话。");
      return;
    }
    try {
      const detail = await api.createSession(null);
      setActiveId(detail.id);
      setItems([]);
      setTokenEstimate(0);
      setContextReport(null);
      setPendingApproval(null);
      setError(null);
      setSidebarOpen(false);
      await refreshSessions();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法创建对话");
    }
  }

  async function deleteSession(id: string) {
    if (running || pendingApproval) {
      setError("当前有任务正在运行（或等待审批），先处理完再删除会话。");
      return;
    }
    if (!window.confirm("删除这个会话？删除后不可恢复。")) return;
    const removed = knownSessions.find((session) => session.id === id) ?? null;
    // 删之前记住它属于哪个项目：null 表示「无项目对话」。
    // 这里不能写 `removed?.projectId ?? activeProjectId`——对话的 projectId 就是 null，
    // 那样会被 ?? 吃掉，误当成当前项目的会话。
    const removedProjectId: string | null = removed
      ? workspace?.chats.some((chat) => chat.id === id)
        ? null
        : removed.projectId ?? activeProjectId ?? null
      : activeProjectId ?? null;
    try {
      await api.deleteSession(id);
      const next = await refreshWorkspace();
      if (id === activeId) {
        // 优先接同组的最近一个（项目会话接着项目会话、对话接着对话），同组空了再看全树
        const sameGroup =
          removedProjectId === null
            ? next?.chats ?? []
            : next?.projects.find((project) => project.id === removedProjectId)?.sessions ?? [];
        const fallback = next
          ? [...next.projects.flatMap((project) => project.sessions), ...next.chats]
          : [];
        const candidate = mostRecent(sameGroup) ?? mostRecent(fallback);
        if (candidate) {
          await openSession(candidate);
        } else {
          const detail = await api.createSession();
          setActiveId(detail.id);
          setItems([]);
          setTokenEstimate(0);
          setContextReport(null);
          await refreshWorkspace();
        }
      }
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法删除会话");
    }
  }

  async function selectMode(mode: ApprovalMode) {
    if (!config || mode === config.approvalMode) return;
    const next = await api.setMode(mode);
    setConfig(next);
  }

  async function setCompactThreshold(percent: number) {
    const next = await api.setCompactThreshold(percent);
    setConfig(next);
  }

  // Composer / 信号面板没有自己的错误位，失败统一落到顶部错误条；
  // 设置面板要就地显示错误，所以它直接调上面两个会抛错的版本。
  function selectModeFromChrome(mode: ApprovalMode) {
    void selectMode(mode).catch((cause: unknown) => {
      setError(cause instanceof Error ? cause.message : "无法切换审批档位");
    });
  }

  function setCompactThresholdFromChrome(percent: number) {
    void setCompactThreshold(percent).catch((cause: unknown) => {
      setError(cause instanceof Error ? cause.message : "无法调整压缩阈值");
    });
  }

  async function renameSession(id: string, title: string) {
    try {
      await api.renameSession(id, title);
      await refreshSessions();
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法重命名会话");
    }
  }

  async function pinSession(id: string, pinned: boolean) {
    try {
      await api.pinSession(id, pinned);
      await refreshSessions();
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法更新置顶状态");
    }
  }

  async function exportSessionMarkdown(id: string) {
    try {
      const { blob, filename } = await api.exportSession(id);
      downloadBlob(blob, filename);
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "无法导出会话");
    }
  }

  async function compactNow(): Promise<string> {
    if (!activeId) throw new Error("没有活动会话");
    const result = await api.compact(activeId);
    try {
      const [nextContext, detail] = await Promise.all([api.context(activeId), api.session(activeId)]);
      setContextReport(nextContext);
      setItems(historyToItems(detail.messages));
      setTokenEstimate(detail.tokenEstimate);
      await refreshSessions();
    } catch {
      // 压缩已经成功，刷新失败只影响显示，不把成功当失败
    }
    if (result.beforeMessages === result.afterMessages) {
      return "没有可压缩的中间段";
    }
    return `已压缩 ${result.beforeMessages} → ${result.afterMessages} 条消息`;
  }

  function patchTurn(id: string, update: (turn: AssistantTurn) => AssistantTurn) {
    setItems((previous) =>
      previous.map((item) => (item.kind === "assistant" && item.id === id ? update(item) : item)),
    );
  }

  /**
   * 就地改一条会话的摘要（标题、条数、置顶…）。
   * <p>
   * 侧边栏读的是 workspace，顶栏标题也从它派生，所以两处都要改；
   * 等这一轮跑完 refreshSessions() 会以服务端为准覆盖回来。
   */
  function patchSession(id: string, update: (session: SessionSummary) => SessionSummary) {
    setSessions((previous) =>
      previous.map((session) => (session.id === id ? update(session) : session)),
    );
    setWorkspace((previous) => {
      if (!previous) return previous;
      return {
        ...previous,
        projects: previous.projects.map((project) => ({
          ...project,
          sessions: project.sessions.map((session) =>
            session.id === id ? update(session) : session,
          ),
        })),
        chats: previous.chats.map((session) => (session.id === id ? update(session) : session)),
      };
    });
  }

  /** 把刚创建的会话挂进树里，不必等下一轮刷新才看见它 */
  function insertSession(summary: SessionSummary, projectId: string | null) {
    setWorkspace((previous) => {
      if (!previous) return previous;
      if (projectId === null) return { ...previous, chats: [summary, ...previous.chats] };
      return {
        ...previous,
        projects: previous.projects.map((project) =>
          project.id === projectId
            ? { ...project, sessions: [summary, ...project.sessions] }
            : project,
        ),
      };
    });
  }

  async function send() {
    const text = input.trim();
    if (!text || running || pendingApproval) return;
    // 切项目途中对话现场正在被清空，这时候发消息会落到错的项目/会话上
    if (projectBusy) {
      setError("正在切换项目，稍等一下再发送。");
      return;
    }

    let sessionId = activeId;
    if (!sessionId) {
      try {
        const detail = await api.createSession();
        sessionId = detail.id;
        setActiveId(detail.id);
        // 归当前项目（body 留空由服务端按 activeProjectId 落）
        insertSession(detail, activeProjectId);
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
    patchSession(sessionId, (session) => ({
      ...session,
      title: session.title === "新会话" ? text.slice(0, 32) : session.title,
      messageCount: session.messageCount + 2,
    }));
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
        workspace={workspace}
        activeId={activeId}
        config={config}
        projectBusy={projectBusy}
        theme={theme}
        open={sidebarOpen}
        onClose={() => setSidebarOpen(false)}
        onSelect={(session) => void openSession(session)}
        onNew={newSession}
        onNewChat={newChat}
        onDelete={deleteSession}
        onRename={renameSession}
        onPin={pinSession}
        onExport={exportSessionMarkdown}
        onOpenProject={switchProject}
        onNewProject={() => setProjectModalOpen(true)}
        onOpenSettings={() => setSettingsOpen(true)}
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
          tokenEstimate={contextTokens}
          contextWindow={contextWindow}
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
          contextTokens={contextTokens}
          contextWindow={contextWindow}
          canCompact={Boolean(activeId) && !running && !pendingApproval && contextTokens > 0}
          onSend={send}
          onCancel={cancel}
          onSelectMode={selectModeFromChrome}
          onSetCompactThreshold={setCompactThresholdFromChrome}
          onCompact={compactNow}
        />
      </main>

      {showInspector ? (
        <SignalPanel
          tokenEstimate={contextTokens}
          contextWindow={contextWindow}
          threshold={threshold}
          sessionId={activeId}
          activeTurn={liveTurn}
          now={now}
          mcp={mcpStatus}
          onThresholdChange={setCompactThresholdFromChrome}
          todos={todos}
          todosLoading={todosLoading}
          todosError={todosError}
        />
      ) : null}

      <SettingsModal
        open={settingsOpen}
        config={config}
        theme={theme}
        onClose={() => setSettingsOpen(false)}
        onSelectMode={selectMode}
        onSetCompactThreshold={setCompactThreshold}
        onThemeChange={setTheme}
        projectId={activeProjectId}
        sessionId={activeId}
        mcpStatus={mcpStatus}
        onMcpStatusChange={setMcpStatus}
      />

      <ProjectModal
        open={projectModalOpen}
        onClose={() => setProjectModalOpen(false)}
        onCreate={createProject}
      />
    </div>
  );
}
