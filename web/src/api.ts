import type {
  AgentEventPayload,
  ApprovalMode,
  CompactResult,
  Config,
  ContextReport,
  McpStatus,
  MemoryFile,
  ProjectListResponse,
  ProjectUsage,
  SessionDetail,
  SessionSummary,
  SessionUsage,
  SkillsResponse,
  TodoResponse,
  WorkspaceResponse,
} from "./types";

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, {
    ...init,
    headers: {
      "Content-Type": "application/json",
      ...(init?.headers ?? {}),
    },
  });
  if (!response.ok) {
    let message = `${response.status} ${response.statusText}`;
    try {
      const body = (await response.json()) as { error?: string };
      if (body.error) message = body.error;
    } catch {
      // keep status text
    }
    throw new Error(message);
  }
  if (response.status === 204) return undefined as T;
  return (await response.json()) as T;
}

export interface ExportedSession {
  blob: Blob;
  /** 优先用服务端 Content-Disposition 里的文件名，没有就自己拼一个 */
  filename: string;
}

function filenameFromDisposition(header: string | null, fallback: string): string {
  if (!header) return fallback;
  // RFC 5987: filename*=UTF-8''xxx，优先用它，中文标题才不会变成乱码
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(header);
  if (encoded?.[1]) {
    try {
      return decodeURIComponent(encoded[1].trim().replace(/^"|"$/g, ""));
    } catch {
      // 落到普通 filename
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header);
  return plain?.[1]?.trim() || fallback;
}

/**
 * 导出会话：服务端直接回 text/markdown 附件，不是 JSON，
 * 所以这里单独走 fetch，不套 request<T>() 的 JSON 解析。
 */
async function fetchSessionMarkdown(id: string): Promise<ExportedSession> {
  const response = await fetch(
    `/api/sessions/${encodeURIComponent(id)}/export?format=markdown`,
    { headers: { Accept: "text/markdown" } },
  );
  if (!response.ok) {
    let message = `${response.status} ${response.statusText}`;
    try {
      const body = (await response.json()) as { error?: string };
      if (body.error) message = body.error;
    } catch {
      // 保留状态文本
    }
    throw new Error(message);
  }
  const blob = await response.blob();
  const fallback = `session-${id}.md`;
  return {
    blob,
    filename: filenameFromDisposition(response.headers.get("Content-Disposition"), fallback),
  };
}

/**
 * POST /api/projects 的响应契约写的是「列表/配置」，两种都可能：
 * 回列表就带 activeProjectId（已经是新项目），回 Config 就带 projectId。
 * 这里用联合类型表达，由调用方归一化，不要赌其中一种。
 */
export type ProjectMutationResponse = ProjectListResponse | Config;

export const api = {
  config: () => request<Config>("/api/config"),
  mcp: () => request<McpStatus>("/api/mcp"),
  /** 重新扫描 mcp.json 并重连所有 server，返回刷新后的状态 */
  reloadMcp: () => request<McpStatus>("/api/mcp/reload", { method: "POST", body: "{}" }),
  skills: () => request<SkillsResponse>("/api/skills"),
  /** 重新扫描项目 skills/ 目录，改完 SKILL.md 不用重启 */
  reloadSkills: () => request<SkillsResponse>("/api/skills/reload", { method: "POST", body: "{}" }),
  memory: () => request<MemoryFile>("/api/memory"),
  usage: () => request<ProjectUsage>("/api/usage"),
  sessionUsage: (id: string) =>
    request<SessionUsage>(`/api/sessions/${encodeURIComponent(id)}/usage`),
  todos: (id: string) => request<TodoResponse>(`/api/sessions/${encodeURIComponent(id)}/todos`),
  projects: () => request<ProjectListResponse>("/api/projects"),
  /**
   * 侧边栏的树状数据源：项目 + 每个项目的会话 + 无项目的对话，一次拿全。
   * 老后端没有这个接口，调用方要能回退到 projects + sessions。
   */
  workspace: () => request<WorkspaceResponse>("/api/workspace"),
  /** 创建后服务端会自动打开新项目，所以响应里已经是新项目了 */
  createProject: (name: string, rootPath: string) =>
    request<ProjectMutationResponse>("/api/projects", {
      method: "POST",
      body: JSON.stringify({ name, rootPath }),
    }),
  /** 切换当前项目，返回切换后的 Config（带 projectId/projectName/projectRoot） */
  openProject: (id: string) =>
    request<Config>(`/api/projects/${encodeURIComponent(id)}/open`, {
      method: "POST",
      body: "{}",
    }),
  context: (sessionId: string) =>
    request<ContextReport>(`/api/sessions/${encodeURIComponent(sessionId)}/context`),
  sessions: () => request<SessionSummary[]>("/api/sessions"),
  session: (id: string) => request<SessionDetail>(`/api/sessions/${encodeURIComponent(id)}`),
  /**
   * 新建会话。`projectId` 显式传 null 表示「无项目对话」；
   * 不传则归当前项目（老后端只认空 body，所以只有明确要无项目时才发字段）。
   */
  createSession: (projectId?: string | null) =>
    request<SessionDetail>("/api/sessions", {
      method: "POST",
      body: projectId === null ? JSON.stringify({ projectId: null }) : "{}",
    }),
  deleteSession: (id: string) =>
    request<{ ok: boolean; deleted: string }>(`/api/sessions/${encodeURIComponent(id)}`, {
      method: "DELETE",
    }),
  setMode: (mode: ApprovalMode) =>
    request<Config>("/api/mode", { method: "POST", body: JSON.stringify({ mode }) }),
  setCompactThreshold: (percent: number) =>
    request<Config>("/api/compact-threshold", { method: "POST", body: JSON.stringify({ percent }) }),
  renameSession: (id: string, title: string) =>
    request<{ ok: boolean; id: string; title: string }>(
      `/api/sessions/${encodeURIComponent(id)}/rename`,
      { method: "POST", body: JSON.stringify({ title }) },
    ),
  pinSession: (id: string, pinned: boolean) =>
    request<{ ok: boolean; id: string; pinned: boolean }>(
      `/api/sessions/${encodeURIComponent(id)}/pin`,
      { method: "POST", body: JSON.stringify({ pinned }) },
    ),
  exportSession: (id: string) => fetchSessionMarkdown(id),
  compact: (sessionId: string) =>
    request<CompactResult>(`/api/sessions/${encodeURIComponent(sessionId)}/compact`, {
      method: "POST",
      body: "{}",
    }),
  decide: (runId: string, approvalId: string, decision: "allow" | "deny" | "always") =>
    request<{ ok: boolean }>(
      `/api/runs/${encodeURIComponent(runId)}/approvals/${encodeURIComponent(approvalId)}`,
      { method: "POST", body: JSON.stringify({ decision }) },
    ),
  cancel: (runId: string) =>
    request<{ ok: boolean }>(`/api/runs/${encodeURIComponent(runId)}/cancel`, { method: "POST", body: "{}" }),
};

/**
 * POST + SSE。浏览器的原生 EventSource 只支持 GET，所以这里用 fetch 读取
 * ReadableStream，自己按空行分帧。服务端每一帧是：
 *
 * event: message.delta
 * data: {"text":"..."}
 *
 */
export async function streamMessage(
  sessionId: string,
  content: string,
  onEvent: (event: string, data: AgentEventPayload) => void,
  signal?: AbortSignal,
): Promise<void> {
  const response = await fetch(`/api/sessions/${encodeURIComponent(sessionId)}/messages`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "text/event-stream" },
    body: JSON.stringify({ content }),
    signal,
  });
  if (!response.ok || !response.body) {
    let message = `请求失败：${response.status}`;
    try {
      const body = (await response.json()) as { error?: string };
      if (body.error) message = body.error;
    } catch {
      // ignore
    }
    throw new Error(message);
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";

  const consume = (block: string) => {
    let event = "message";
    const data: string[] = [];
    for (const rawLine of block.split(/\r?\n/)) {
      if (!rawLine || rawLine.startsWith(":")) continue;
      if (rawLine.startsWith("event:")) event = rawLine.slice(6).trim();
      else if (rawLine.startsWith("data:")) data.push(rawLine.slice(5).trimStart());
    }
    if (!data.length) return;
    const text = data.join("\n");
    try {
      onEvent(event, JSON.parse(text) as AgentEventPayload);
    } catch {
      onEvent(event, { message: text });
    }
  };

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    buffer = buffer.replace(/\r\n/g, "\n");
    let boundary = buffer.indexOf("\n\n");
    while (boundary >= 0) {
      const block = buffer.slice(0, boundary);
      buffer = buffer.slice(boundary + 2);
      consume(block);
      boundary = buffer.indexOf("\n\n");
    }
  }
  if (buffer.trim()) consume(buffer);
}
