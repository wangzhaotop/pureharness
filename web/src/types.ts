export type Theme = "light" | "dark";

export type ApprovalMode = "confirm" | "auto" | "full";

export interface McpServerStatus {
  name: string;
  transport: string;
  toolLoading?: string;
  sampling?: boolean;
  oauth?: boolean;
  connected: boolean;
  error?: string;
  tools: string[];
  resources: number;
  prompts: number;
}

export interface McpStatus {
  configured: boolean;
  configPath: string;
  notificationCount: number;
  servers: McpServerStatus[];
}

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
  /** 存盘时单独补的用量，不是协议字段。老会话文件没有。 */
  usage?: TokenUsage;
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

/** 服务端返回的真实 token 用量。跟 tokenEstimate（本地硬估）不是一回事。 */
export interface TokenUsage {
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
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
  /** 本次 run 的真实用量，run.end 时才有。Mock 模式或网关不回 usage 时是 undefined。 */
  usage?: TokenUsage;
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
  usage?: TokenUsage;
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
