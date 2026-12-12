import type { AssistantTurn, ChatItem, MessageWire, ToolRun } from "./types";

export function formatClock(value: number): string {
  return new Date(value).toLocaleTimeString("zh-CN", { hour: "2-digit", minute: "2-digit" });
}

export function formatSessionTime(value: number): string {
  const date = new Date(value);
  const now = new Date();
  const sameDay = date.toDateString() === now.toDateString();
  if (sameDay) return formatClock(value);
  return `${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
}

export function formatElapsed(ms: number): string {
  const total = Math.max(0, ms);
  const minutes = Math.floor(total / 60000);
  const seconds = Math.floor((total % 60000) / 1000);
  const tenths = Math.floor((total % 1000) / 100);
  return `${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}.${tenths}`;
}

export function formatDuration(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return "—";
  if (ms > 60_000) return "—";
  if (ms < 1000) return `${Math.round(ms)}ms`;
  return `${(ms / 1000).toFixed(1)}s`;
}

export function historyToItems(messages: MessageWire[]): ChatItem[] {
  const items: ChatItem[] = [];
  let current: AssistantTurn | null = null;
  let round = 0;
  let userIndex = 0;
  let assistantIndex = 0;

  for (const message of messages) {
    if (message.role === "system") continue;

    if (message.role === "user") {
      userIndex += 1;
      round = 0;
      current = null;
      items.push({
        kind: "user",
        id: `history-user-${userIndex}`,
        content: message.content,
        time: 0,
      });
      continue;
    }

    if (message.role === "assistant") {
      if (!current) {
        assistantIndex += 1;
        round += 1;
        current = {
          kind: "assistant",
          id: `history-assistant-${assistantIndex}`,
          round,
          content: "",
          reasoning: "",
          tools: [],
          events: [],
          status: "done",
          startedAt: 0,
        };
        items.push(current);
      } else {
        round += 1;
        current.round = round;
      }

      for (const call of message.toolCalls ?? []) {
        current.tools.push({
          id: call.id,
          name: call.name,
          args: call.arguments,
          status: "running",
          startedAt: 0,
        });
      }
      if (message.content) current.content += message.content;
      // 一轮可能有多次模型调用（每次工具调用后都要再问一次），用量要累加
      if (message.usage) {
        current.usage = current.usage
          ? {
              promptTokens: current.usage.promptTokens + message.usage.promptTokens,
              completionTokens: current.usage.completionTokens + message.usage.completionTokens,
              totalTokens: current.usage.totalTokens + message.usage.totalTokens,
            }
          : { ...message.usage };
      }
      continue;
    }

    if (message.role === "tool" && current) {
      const tool = current.tools.find((item) => item.id === message.toolCallId);
      if (tool) {
        tool.result = message.content;
        tool.status =
          message.content.startsWith("错误：") || message.content.startsWith("用户拒绝")
            ? "error"
            : "success";
        tool.finishedAt = 0;
      }
    }
  }

  return items;
}

export function toolIconName(name: string): string {
  switch (name) {
    case "fs_glob":
      return "folder-search";
    case "fs_grep":
      return "search";
    case "fs_read":
      return "file-code-2";
    case "fs_write":
      return "file-plus-2";
    case "fs_edit":
      return "file-pen-line";
    case "web_fetch":
      return "globe";
    case "run_command":
      return "terminal";
    case "calculator":
      return "calculator";
    case "get_time":
      return "clock";
    case "subagent":
      return "orbit";
    default:
      return "wrench";
  }
}

export function parseToolArgs(args: string): Record<string, unknown> {
  try {
    const parsed = JSON.parse(args) as unknown;
    return parsed && typeof parsed === "object" ? (parsed as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

export function safeString(value: unknown): string {
  if (value === null || value === undefined) return "";
  return typeof value === "string" ? value : JSON.stringify(value, null, 2);
}

export function riskLabel(risk: string): string {
  switch (risk) {
    case "HIGH":
      return "高风险 · 写入";
    case "MEDIUM":
      return "中风险 · 执行";
    default:
      return "低风险 · 只读";
  }
}

export function modeLabel(mode: string): string {
  switch (mode) {
    case "auto":
      return "自主模式";
    case "full":
      return "完全访问";
    default:
      return "变更前确认";
  }
}

export function nextMode(mode: string): "confirm" | "auto" | "full" {
  if (mode === "confirm") return "auto";
  if (mode === "auto") return "full";
  return "confirm";
}

export function summarizeTool(tool: ToolRun): string {
  if (tool.status === "running") return "运行中";
  if (tool.status === "error") return "失败";
  return "完成";
}
