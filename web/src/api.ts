import type {
  AgentEventPayload,
  ApprovalMode,
  Config,
  McpStatus,
  SessionDetail,
  SessionSummary,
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

export const api = {
  config: () => request<Config>("/api/config"),
  mcp: () => request<McpStatus>("/api/mcp"),
  sessions: () => request<SessionSummary[]>("/api/sessions"),
  session: (id: string) => request<SessionDetail>(`/api/sessions/${encodeURIComponent(id)}`),
  createSession: () => request<SessionDetail>("/api/sessions", { method: "POST", body: "{}" }),
  setMode: (mode: ApprovalMode) =>
    request<Config>("/api/mode", { method: "POST", body: JSON.stringify({ mode }) }),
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
