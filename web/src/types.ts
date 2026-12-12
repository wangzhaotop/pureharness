export type Theme = "light" | "dark";

export type ApprovalMode = "confirm" | "auto" | "full";

export interface Config {
  model: string;
  modelDescription: string;
  mock: boolean;
  workspace: string;
  approvalMode: ApprovalMode;
  compactThreshold: number;
  compactKeepRecent: number;
  tools: string[];
}

export interface SessionSummary {
  id: string;
  title: string;
  messageCount: number;
  createdAt: number;
  updatedAt: number;
  tokenEstimate: number;
}

export interface ToolCallWire {
  id: string;
  name: string;
  arguments: string;
}

export interface MessageWire {
  role: "system" | "user" | "assistant" | "tool";
  content: string;
  toolCalls?: ToolCallWire[];
  toolCallId?: string;
}

export interface SessionDetail extends SessionSummary {
  messages: MessageWire[];
}

export type ToolStatus = "running" | "success" | "error";

export interface ToolRun {
  id: string;
  name: string;
  args: string;
  status: ToolStatus;
  result?: string;
  startedAt: number;
  finishedAt?: number;
}

export interface SystemEvent {
  kind: "compact" | "compact-failed" | "truncate" | "cancelled";
  text: string;
}

export interface PendingApproval {
  runId: string;
  approvalId: string;
  tool: string;
  args: string;
  risk: "LOW" | "MEDIUM" | "HIGH" | string;
}

export type TurnStatus = "streaming" | "waiting" | "done" | "error" | "cancelled";

export interface AssistantTurn {
  kind: "assistant";
  id: string;
  round: number;
  content: string;
  reasoning: string;
  tools: ToolRun[];
  events: SystemEvent[];
  status: TurnStatus;
  startedAt: number;
  endedAt?: number;
  error?: string;
  approval?: PendingApproval;
}

export interface UserItem {
  kind: "user";
  id: string;
  content: string;
  time: number;
}

export type ChatItem = UserItem | AssistantTurn;

export interface AgentEventPayload {
  [key: string]: unknown;
  text?: string;
  runId?: string;
  sessionId?: string;
  tokenEstimate?: number;
  model?: string;
  round?: number;
  historySize?: number;
  id?: string;
  name?: string;
  arguments?: string;
  startedAt?: number;
  finishedAt?: number;
  content?: string;
  isError?: boolean;
  before?: number;
  after?: number;
  reason?: string;
  message?: string;
  approvalId?: string;
  tool?: string;
  risk?: string;
  decision?: string;
}
