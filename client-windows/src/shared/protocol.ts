/**
 * App Server 连接状态。
 */
export type ConnectionStatus =
  | "starting"
  | "ready"
  | "stopping"
  | "stopped"
  | "failed";

/**
 * 与后端持久化 Turn 状态保持一致的客户端协议类型。
 */
export type TurnStatus =
  | "CREATED"
  | "QUEUED"
  | "RUNNING"
  | "WAITING_APPROVAL"
  | "RECOVERING"
  | "COMPLETED"
  | "ABORTED"
  | "RECONCILIATION_REQUIRED"
  | "FAILED"
  | "CANCELLED";

/**
 * 与后端持久化 Thread 状态保持一致的客户端协议类型。
 */
export type ThreadStatus =
  | "CREATED"
  | "IDLE"
  | "RUNNING"
  | "WAITING_APPROVAL"
  | "RECOVERING"
  | "FAILED"
  | "CANCELLED"
  | "ARCHIVED";

/**
 * 客户端可展示的 Thread 摘要。
 */
export interface ThreadView {
  id: string;
  providerId: string;
  modelId: string;
  workspaceId: string;
  workingDirectory: string;
  status: ThreadStatus;
  version: number;
}

/**
 * 客户端恢复的一次 Turn。
 */
export interface TurnView {
  id: string;
  threadId: string;
  sequence: number;
  status: TurnStatus;
  inputKind: string;
  userInput: string;
  createdAt: string;
  updatedAt: string;
}

/**
 * 持久化完成 Item。
 */
export interface AgentItemView {
  sequence: number;
  itemId: string;
  threadId: string;
  turnId: string;
  taskId?: string;
  stepId?: string;
  type: string;
  payload: string;
  createdAt: string;
}

/**
 * Thread 读取结果。
 */
export interface ThreadReadResult {
  thread: ThreadView;
  turns: TurnView[];
  items: AgentItemView[];
}

/**
 * Turn 提交回执。
 */
export interface SubmissionView {
  submissionId: string;
  threadId: string;
  turnId: string;
  taskId: string;
  disposition: string;
}

/**
 * 实时文本增量。
 */
export interface ModelDeltaView {
  threadId: string;
  turnId: string;
  taskId: string;
  stepId: string;
  modelAttempt: number;
  sequence: number;
  outputIndex: number;
  contentIndex: number;
  delta: string;
}

/**
 * 客户端安全的模型能力摘要。
 */
export interface ModelCapabilitiesView {
  functionTools: boolean;
  parallelToolCalls: boolean;
  strictToolSchema: boolean;
  reasoningStateReplay: boolean;
}

/**
 * 服务端已经启用并登记的模型。
 */
export interface ModelView {
  providerId: string;
  modelId: string;
  protocol: string;
  capabilities: ModelCapabilitiesView;
}

/**
 * Codex 风格模型目录响应。
 */
export interface ModelListResult {
  data: ModelView[];
  nextCursor: string | null;
}

/**
 * Renderer 可以向主进程报告的安全上下文。
 */
export interface DiagnosticContextUpdate {
  providerId?: string;
  modelId?: string;
  workspaceId?: string;
  threadId?: string;
}

/**
 * 客户端诊断面板使用的有界安全快照。
 */
export interface DiagnosticSnapshot {
  clientVersion: string;
  serverVersion?: string;
  connectionStatus: ConnectionStatus;
  startedAt?: string;
  lastProtocolActivityAt?: string;
  providerId?: string;
  modelId?: string;
  workspaceId?: string;
  threadId?: string;
  turnId?: string;
  taskId?: string;
  stepId?: string;
  modelAttempt?: number;
  retryCount: number;
  safeErrorKind?: string;
  pendingRequests: number;
  latestItemSequence: number;
  recentLogs: string[];
}

/**
 * 客户端可展示的审批请求。
 */
export interface ApprovalView {
  requestId: string;
  threadId: string;
  turnId: string;
  taskId: string;
  taskAttempt: number;
  toolName: string;
  summary: string;
  suggestedScope: string;
  permissions: Array<{
    kind: string;
    action: string;
    resource: string;
  }>;
  createdAt: string;
}

/**
 * App Server 通知。
 */
export interface AppServerNotification {
  method: string;
  params: unknown;
}

/**
 * App Server 主动请求。
 */
export interface AppServerRequest {
  id: string;
  method: string;
  params: unknown;
}

/**
 * Preload 暴露给 Renderer 的最小客户端 API。
 */
export interface InfinityDesktopApi {
  start(): Promise<void>;
  stop(): Promise<void>;
  status(): Promise<ConnectionStatus>;
  diagnostics(): Promise<DiagnosticSnapshot>;
  reportDiagnosticContext(update: DiagnosticContextUpdate): Promise<void>;
  copyDiagnosticSummary(): Promise<void>;
  openLogDirectory(): Promise<void>;
  request<T>(method: string, params: unknown): Promise<T>;
  respond(id: string, result?: unknown, error?: { code: number; message: string }): Promise<void>;
  onStatus(listener: (status: ConnectionStatus) => void): () => void;
  onNotification(listener: (event: AppServerNotification) => void): () => void;
  onServerRequest(listener: (request: AppServerRequest) => void): () => void;
}

declare global {
  interface Window {
    infinityAgent: InfinityDesktopApi;
  }
}
