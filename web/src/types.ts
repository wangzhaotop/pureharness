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
  /** 这个 server 从哪个 mcp.json 读出来的 */
  source?: string;
  /** global = ~/.pureharness/mcp.json 共享；project = 项目自己的 mcp.json */
  scope?: "global" | "project";
}

export interface McpStatus {
  configured: boolean;
  configPath: string;
  /** 全部读过的配置文件，低优先级在前：全局 → 项目 */
  configPaths?: string[];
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
  contextWindow: number;
  tools: string[];
  skills?: string[];
  /** 当前项目。老后端（Phase 2 之前）没有这三个字段，所以都可选。 */
  projectId?: string;
  projectName?: string;
  projectRoot?: string;
}

/** 一个项目 = 一个工作空间根目录。会话、AGENTS.md、skills、mcp 都以它为边界。 */
export interface Project {
  id: string;
  name: string;
  rootPath: string;
  createdAt: number;
  lastOpenedAt: number;
}

/** GET /api/projects：项目列表 + 当前打开的项目。 */
export interface ProjectListResponse {
  activeProjectId: string;
  projects: Project[];
}

/** GET /api/workspace 里的项目：项目信息 + 挂在它下面的会话。 */
export interface WorkspaceProject extends Project {
  sessions: SessionSummary[];
}

/**
 * GET /api/workspace：侧边栏的一次性数据源。
 * <p>
 * 把「项目列表 + 每个项目的会话 + 无项目的对话」压成一个响应，
 * 侧边栏就不用再拼 sessions / projects 两个请求了。
 */
export interface WorkspaceResponse {
  activeProjectId: string;
  projects: WorkspaceProject[];
  /** 无项目的对话（projectId 为 null），不属于任何工作空间。 */
  chats: SessionSummary[];
}

export interface ContextPart {
  key: "system" | "tools" | "skills" | "toolResults" | "conversation" | string;
  label: string;
  tokens: number;
  count: number;
}

export interface ContextRound {
  round: number;
  tokens: number;
  messages: number;
}

export interface ContextTool {
  name: string;
  schemaTokens: number;
  resultTokens: number;
  argumentTokens: number;
  calls: number;
}

export interface ContextReport {
  windowTokens: number;
  compactThreshold: number;
  usedTokens: number;
  remainingTokens: number;
  usedPercent: number;
  summaryTokens: number;
  skillL1Tokens: number;
  skillLoadedTokens: number;
  promptTokens: number;
  cachedTokens: number;
  newTokens: number;
  cacheReported: boolean;
  cacheHitRate: number;
  turns: number;
  averageRequestTokens: number;
  estimatedRequestsLeft: number;
  parts: ContextPart[];
  rounds: ContextRound[];
  tools: ContextTool[];
}

export interface SessionSummary {
  id: string;
  title: string;
  messageCount: number;
  createdAt: number;
  updatedAt: number;
  tokenEstimate: number;
  /** 置顶会话排在列表最前，并带 Pin 标识。老会话文件没有这个字段。 */
  pinned?: boolean;
  /** 会话归属的项目；null 表示「无项目」的对话。老后端没有这个字段。 */
  projectId?: string | null;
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

export interface CompactResult {
  beforeMessages: number;
  afterMessages: number;
  beforeTokens: number;
  afterTokens: number;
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
  cachedTokens?: number;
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

/** GET /api/skills 与 POST /api/skills/reload 的响应。 */
export interface SkillSummary {
  name: string;
  description: string;
  triggers: string[];
  /** global = ~/.pureharness/skills 共享技能；project = 项目自己的 skills/ */
  scope?: "global" | "project";
}

export interface SkillsResponse {
  projectId: string;
  /** 主目录（项目优先）。老后端没有 roots，前端要能兼容 */
  rootPath: string;
  /** 全部扫描目录，低优先级在前：全局 → 项目 */
  roots?: string[];
  /** 全局技能目录：~/.pureharness/skills，所有项目共享 */
  globalRoot?: string;
  skills: SkillSummary[];
}

/** GET /api/memory：项目根目录的 AGENTS.md。文件不存在时 exists 为 false。 */
export interface MemoryFile {
  projectId: string;
  path: string;
  exists: boolean;
  content: string;
  updatedAt: number;
}

export type TodoStatus = "pending" | "in_progress" | "done";

export interface TodoItem {
  id: string;
  text: string;
  status: TodoStatus;
}

/** GET /api/sessions/{id}/todos */
export interface TodoResponse {
  sessionId: string;
  todos: TodoItem[];
}

/** 单会话用量：GET /api/sessions/{id}/usage。 */
export interface SessionUsage {
  sessionId: string;
  title: string;
  model: string;
  promptTokens: number;
  completionTokens: number;
  cachedTokens: number;
  totalTokens: number;
  messageCount: number;
}

export interface UsageTotals {
  promptTokens: number;
  completionTokens: number;
  cachedTokens: number;
  totalTokens: number;
}

/** 项目级用量：GET /api/usage。sessions 里的 id 是会话 id。 */
export interface ProjectUsage {
  model: string;
  totals: UsageTotals;
  sessions: Array<{
    id: string;
    title: string;
    promptTokens: number;
    completionTokens: number;
    cachedTokens: number;
    totalTokens: number;
    messageCount: number;
  }>;
}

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
