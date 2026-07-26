import {
  FormEvent,
  KeyboardEvent,
  useCallback,
  useEffect,
  useMemo,
  useReducer,
  useRef,
  useState
} from "react";
import type {
  AgentItemView,
  AppServerNotification,
  AppServerRequest,
  ApprovalView,
  ConnectionStatus,
  DiagnosticSnapshot,
  ModelDeltaView,
  ModelListResult,
  ModelView,
  SubmissionView,
  ThreadReadResult,
  ThreadView,
  TurnStatus,
  TurnView
} from "../shared/protocol";
import {
  conversationReducer,
  initialConversationState,
  selectStreamingReplies
} from "./conversation-state";

const MAXIMUM_RETAINED_ITEMS = 2_000;
const MAXIMUM_RENDERED_ITEMS = 500;
const TERMINAL_TURN_STATUSES = new Set<TurnStatus>([
  "COMPLETED",
  "ABORTED",
  "RECONCILIATION_REQUIRED",
  "FAILED",
  "CANCELLED"
]);

/**
 * Windows 客户端 C3 主界面。
 *
 * <p>持久化 Item 是回复正文的权威事实；模型 delta 只用于当前尝试的临时投影。
 * 页面重载、断线和 Thread 切换都从 App Server 重建状态，不使用 Renderer 内存恢复任务。</p>
 */
export function App(): React.JSX.Element {
  const [status, setStatus] = useState<ConnectionStatus>("starting");
  const [threads, setThreads] = useState<ThreadView[]>([]);
  const [models, setModels] = useState<ModelView[]>([]);
  const [selectedThread, setSelectedThread] = useState<ThreadView>();
  const [conversation, dispatchConversation] = useReducer(
    conversationReducer,
    undefined,
    initialConversationState
  );
  const [approval, setApproval] = useState<{
    request: AppServerRequest;
    value: ApprovalView;
  }>();
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [diagnosticOpen, setDiagnosticOpen] = useState(false);
  const [diagnostics, setDiagnostics] = useState<DiagnosticSnapshot>();
  const [createForm, setCreateForm] = useState({
    providerId: "",
    modelId: "",
    workspaceId: "default",
    workingDirectory: "."
  });
  const subscribedThreadId = useRef<string | undefined>(undefined);
  const selectedThreadRef = useRef<ThreadView | undefined>(undefined);
  const timelineRef = useRef<HTMLDivElement>(null);

  /** 让异步协议回调读取最新 Thread，而不随选择变化重复注册 IPC 监听器。 */
  useEffect(() => {
    selectedThreadRef.current = selectedThread;
  }, [selectedThread]);

  /** 从服务端刷新最近 Thread。 */
  const loadThreads = useCallback(async (): Promise<void> => {
    const values = await window.infinityAgent.request<ThreadView[]>(
      "thread/list",
      { limit: 100 }
    );
    setThreads(values);
  }, []);

  /** 读取服务端模型目录，并使用稳定排序后的第一项作为初始选择。 */
  const loadModels = useCallback(async (): Promise<void> => {
    const result = await window.infinityAgent.request<ModelListResult>(
      "model/list",
      {}
    );
    setModels(result.data);
    const first = result.data[0];
    setCreateForm((current) => {
      if (!first || isRegisteredModel(result.data, current.providerId, current.modelId)) {
        return current;
      }
      return {
        ...current,
        providerId: first.providerId,
        modelId: first.modelId
      };
    });
  }, []);

  /** 读取并订阅一个 Thread；先清理旧临时流，再加载权威历史。 */
  const openThread = useCallback(async (thread: ThreadView): Promise<void> => {
    setError("");
    dispatchConversation({ type: "RESET_THREAD", threadId: thread.id });
    const previousThreadId = subscribedThreadId.current;
    if (previousThreadId && previousThreadId !== thread.id) {
      await window.infinityAgent.request(
        "thread/unsubscribe",
        { threadId: previousThreadId, afterSequence: 0 }
      );
    }
    const result = await window.infinityAgent.request<ThreadReadResult>(
      "thread/read",
      { threadId: thread.id, afterSequence: 0 }
    );
    setSelectedThread(result.thread);
    dispatchConversation({
      type: "RESET_THREAD",
      threadId: result.thread.id,
      turns: result.turns,
      items: result.items.slice(-MAXIMUM_RETAINED_ITEMS)
    });
    const lastSequence = result.items.at(-1)?.sequence ?? 0;
    await window.infinityAgent.request(
      "thread/subscribe",
      { threadId: thread.id, afterSequence: lastSequence }
    );
    subscribedThreadId.current = thread.id;
  }, []);

  /** 生命周期边界后重读 Thread/Turn；正文仍由 item/completed 单调合并。 */
  const refreshSelectedThread = useCallback(async (afterSequence: number): Promise<void> => {
    const thread = selectedThreadRef.current;
    if (!thread) {
      return;
    }
    const result = await window.infinityAgent.request<ThreadReadResult>(
      "thread/read",
      { threadId: thread.id, afterSequence }
    );
    setSelectedThread(result.thread);
    dispatchConversation({
      type: "REPLACE_TURNS",
      threadId: result.thread.id,
      turns: result.turns
    });
    await loadThreads();
  }, [loadThreads]);

  /** 处理 App Server 通知，严格区分临时 delta 和权威 Item。 */
  const handleNotification = useCallback((event: AppServerNotification): void => {
    const currentThreadId = selectedThreadRef.current?.id;
    if (event.method === "item/completed") {
      const item = event.params as AgentItemView;
      if (item.threadId !== currentThreadId) {
        return;
      }
      dispatchConversation({
        type: "ACCEPT_ITEM",
        item,
        maximumItems: MAXIMUM_RETAINED_ITEMS
      });
      if (isLifecycleBoundary(item.type)) {
        void refreshSelectedThread(item.sequence).catch(() =>
          setError("会话状态刷新失败")
        );
      }
      return;
    }
    if (event.method === "item/agentMessage/delta") {
      const delta = event.params as ModelDeltaView;
      if (delta.threadId === currentThreadId) {
        dispatchConversation({ type: "ACCEPT_DELTA", delta });
      }
      return;
    }
    if (event.method === "thread/resyncRequired") {
      const thread = selectedThreadRef.current;
      if (thread) {
        void openThread(thread).catch(() => setError("会话重新同步失败"));
      }
    }
  }, [openThread, refreshSelectedThread]);

  /** 处理 App Server 主动审批请求。 */
  const handleServerRequest = useCallback((request: AppServerRequest): void => {
    if (request.method === "item/commandExecution/requestApproval") {
      setApproval({ request, value: request.params as ApprovalView });
    }
  }, []);

  /** 安装连接监听并启动 App Server；解除函数防止页面重载累积监听器。 */
  useEffect(() => {
    const removeStatus = window.infinityAgent.onStatus(setStatus);
    const removeNotification = window.infinityAgent.onNotification(handleNotification);
    const removeRequest = window.infinityAgent.onServerRequest(handleServerRequest);
    void window.infinityAgent.start()
      .then(async () => {
        setStatus("ready");
        await Promise.all([loadModels(), loadThreads()]);
      })
      .catch((failure: unknown) => {
        setStatus("failed");
        setError(errorMessage(failure));
      });
    return () => {
      removeStatus();
      removeNotification();
      removeRequest();
    };
  }, [handleNotification, handleServerRequest, loadModels, loadThreads]);

  /** 把当前选择同步给主进程诊断上下文，且不传递 Prompt 或宿主路径。 */
  useEffect(() => {
    void window.infinityAgent.reportDiagnosticContext({
      providerId: selectedThread?.providerId ?? (createForm.providerId || undefined),
      modelId: selectedThread?.modelId ?? (createForm.modelId || undefined),
      workspaceId: selectedThread?.workspaceId ?? (createForm.workspaceId || undefined),
      threadId: selectedThread?.id
    });
  }, [
    createForm.modelId,
    createForm.providerId,
    createForm.workspaceId,
    selectedThread
  ]);

  const turns = conversation.turns;
  const items = conversation.items;
  const streamingReplies = useMemo(
    () => selectStreamingReplies(conversation),
    [conversation]
  );
  const activeTurn = useMemo(
    () => [...turns].reverse().find((turn) =>
      !TERMINAL_TURN_STATUSES.has(turn.status)
    ),
    [turns]
  );

  /** 新内容到达后滚动到时间线底部，避免长回复停留在旧位置。 */
  useEffect(() => {
    const timeline = timelineRef.current;
    if (timeline) {
      timeline.scrollTop = timeline.scrollHeight;
    }
  }, [items.length, streamingReplies]);

  const providers = useMemo(
    () => [...new Set(models.map((model) => model.providerId))],
    [models]
  );
  const providerModels = useMemo(
    () => models.filter((model) => model.providerId === createForm.providerId),
    [createForm.providerId, models]
  );
  const modelSelectionValid = isRegisteredModel(
    models,
    createForm.providerId,
    createForm.modelId
  );

  /** 创建新 Thread 并立即订阅。 */
  const createThread = async (event: FormEvent): Promise<void> => {
    event.preventDefault();
    if (!modelSelectionValid) {
      setError("请选择服务端已启用的模型");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const thread = await window.infinityAgent.request<ThreadView>(
        "thread/start",
        createForm
      );
      await loadThreads();
      await openThread(thread);
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  };

  /** 启动新 Turn，或在活动 Turn 存在时显式走 Steer。 */
  const submitMessage = async (event: FormEvent): Promise<void> => {
    event.preventDefault();
    const text = message;
    if (!selectedThread || !text.trim() || busy) {
      return;
    }
    setBusy(true);
    setError("");
    try {
      let receipt: SubmissionView;
      if (activeTurn) {
        receipt = await window.infinityAgent.request<SubmissionView>(
          "turn/steer",
          {
            threadId: selectedThread.id,
            expectedTurnId: activeTurn.id,
            messageId: crypto.randomUUID(),
            text
          }
        );
      } else {
        receipt = await window.infinityAgent.request<SubmissionView>(
          "turn/start",
          { threadId: selectedThread.id, text }
        );
      }
      setMessage("");
      if (!activeTurn) {
        const now = new Date().toISOString();
        dispatchConversation({
          type: "REPLACE_TURNS",
          threadId: selectedThread.id,
          turns: [...turns, {
            id: receipt.turnId,
            threadId: receipt.threadId,
            sequence: turns.length + 1,
            status: "QUEUED",
            inputKind: "USER",
            userInput: text,
            createdAt: now,
            updatedAt: now
          }]
        });
      }
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  };

  /** Enter 发送，Shift+Enter 保留换行。 */
  const handleComposerKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>): void => {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      event.currentTarget.form?.requestSubmit();
    }
  };

  /** 使用 Thread/Turn 围栏中断当前任务。 */
  const interrupt = async (): Promise<void> => {
    if (!selectedThread || !activeTurn) {
      return;
    }
    setBusy(true);
    try {
      await window.infinityAgent.request(
        "turn/interrupt",
        { threadId: selectedThread.id, turnId: activeTurn.id }
      );
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  };

  /** 回答审批请求。 */
  const decideApproval = async (
    outcome: "APPROVE" | "DENY" | "CANCEL"
  ): Promise<void> => {
    const current = approval;
    if (!current) {
      return;
    }
    setApproval(undefined);
    try {
      await window.infinityAgent.respond(current.request.id, {
        outcome,
        scope: "CALL"
      });
    } catch (failure) {
      setError(errorMessage(failure));
    }
  };

  /** 从主进程刷新有界安全诊断。 */
  const refreshDiagnostics = async (): Promise<void> => {
    setDiagnostics(await window.infinityAgent.diagnostics());
  };

  /** 打开诊断面板时立即读取快照。 */
  const toggleDiagnostics = (): void => {
    const next = !diagnosticOpen;
    setDiagnosticOpen(next);
    if (next) {
      void refreshDiagnostics().catch((failure) => setError(errorMessage(failure)));
    }
  };

  const visibleItems = items.slice(-MAXIMUM_RENDERED_ITEMS);

  return (
    <main className={diagnosticOpen ? "shell diagnostics-open" : "shell"}>
      <aside className="sidebar">
        <div className="brand">
          <span className="brand-mark">∞</span>
          <div>
            <strong>Infinity Agent</strong>
            <small className={`status ${status}`}>{statusLabel(status)}</small>
          </div>
          <button
            type="button"
            className="icon-button secondary"
            title="运行诊断"
            onClick={toggleDiagnostics}
          >
            诊断
          </button>
        </div>

        <form className="create-thread" onSubmit={createThread}>
          <label>
            Provider
            <select
              value={createForm.providerId}
              onChange={(event) => {
                const providerId = event.target.value;
                const modelId = models.find((model) =>
                  model.providerId === providerId
                )?.modelId ?? "";
                setCreateForm({ ...createForm, providerId, modelId });
              }}
            >
              {providers.map((provider) => (
                <option value={provider} key={provider}>{provider}</option>
              ))}
            </select>
          </label>
          <label>
            Model
            <select
              value={createForm.modelId}
              onChange={(event) => setCreateForm({
                ...createForm,
                modelId: event.target.value
              })}
            >
              {providerModels.map((model) => (
                <option value={model.modelId} key={model.modelId}>
                  {model.modelId}
                </option>
              ))}
            </select>
          </label>
          {models.length === 0 && status === "ready" && (
            <p className="field-warning">服务端没有启用可用模型。</p>
          )}
          <div className="field-row">
            <label>
              Workspace
              <input
                value={createForm.workspaceId}
                onChange={(event) => setCreateForm({
                  ...createForm,
                  workspaceId: event.target.value
                })}
              />
            </label>
            <label>
              Directory
              <input
                value={createForm.workingDirectory}
                onChange={(event) => setCreateForm({
                  ...createForm,
                  workingDirectory: event.target.value
                })}
              />
            </label>
          </div>
          <button disabled={status !== "ready" || busy || !modelSelectionValid}>
            新建会话
          </button>
        </form>

        <nav className="thread-list" aria-label="会话列表">
          {threads.map((thread) => (
            <button
              type="button"
              key={thread.id}
              className={selectedThread?.id === thread.id ? "thread active" : "thread"}
              onClick={() => void openThread(thread).catch((failure) =>
                setError(errorMessage(failure))
              )}
            >
              <span>{thread.modelId}</span>
              <small>{thread.workspaceId} · {thread.status}</small>
            </button>
          ))}
          {threads.length === 0 && (
            <p className="empty">创建第一个会话开始工作。</p>
          )}
        </nav>
      </aside>

      <section className="conversation">
        <header className="conversation-header">
          <div>
            <h1>{selectedThread ? selectedThread.modelId : "选择一个会话"}</h1>
            <p>
              {selectedThread
                ? `${selectedThread.workspaceId}/${selectedThread.workingDirectory}`
                : "Thread / Turn / Item"}
            </p>
          </div>
          {activeTurn && (
            <button className="danger secondary" disabled={busy} onClick={() => void interrupt()}>
              中断
            </button>
          )}
        </header>

        <div className="timeline" ref={timelineRef}>
          {!selectedThread && (
            <div className="welcome">
              <span>∞</span>
              <h2>长期任务，从可恢复的会话开始</h2>
              <p>创建 Thread 后，客户端会订阅持久化 Item，并实时展示模型输出。</p>
            </div>
          )}
          {selectedThread && turns.map((turn) => (
            <section className="turn-group" key={turn.id}>
              <article className="message user">
                <div className="message-meta">
                  用户 · Turn {turn.sequence}
                  <span className={`turn-state ${turn.status.toLowerCase()}`}>
                    {turnRuntimeLabel(turn, visibleItems)}
                  </span>
                </div>
                <div className="message-body">{turn.userInput}</div>
              </article>
              {visibleItems
                .filter((item) => item.turnId === turn.id)
                .map((item) => <ItemCard item={item} key={item.sequence} />)}
            </section>
          ))}
          {streamingReplies.map((stream) => (
            <article
              className="message assistant streaming"
              key={[
                stream.stepId,
                stream.modelAttempt,
                stream.outputIndex,
                stream.contentIndex
              ].join(":")}
            >
              <div className="message-meta">
                Agent · 正在生成 · Attempt {stream.modelAttempt}
              </div>
              <div className="message-body">{stream.text}</div>
            </article>
          ))}
        </div>

        {error && <div className="error-banner">{error}</div>}

        <form className="composer" onSubmit={submitMessage}>
          <textarea
            value={message}
            onChange={(event) => setMessage(event.target.value.slice(0, 100_000))}
            onKeyDown={handleComposerKeyDown}
            placeholder={activeTurn ? "向当前 Turn 发送纠偏信息…" : "输入任务…"}
            disabled={!selectedThread || status !== "ready"}
            rows={3}
          />
          <div className="composer-actions">
            <span>
              {activeTurn
                ? "Steer 当前 Turn · Enter 发送"
                : "启动新 Turn · Enter 发送"}
            </span>
            <button
              disabled={!selectedThread || !message.trim() || status !== "ready" || busy}
            >
              {activeTurn ? "纠偏" : "发送"}
            </button>
          </div>
        </form>
      </section>

      {diagnosticOpen && (
        <DiagnosticPanel
          value={diagnostics}
          onClose={() => setDiagnosticOpen(false)}
          onRefresh={() => void refreshDiagnostics().catch((failure) =>
            setError(errorMessage(failure))
          )}
        />
      )}

      {approval && (
        <div className="modal-backdrop" role="presentation">
          <section className="approval-modal" role="dialog" aria-modal="true">
            <h2>需要你的批准</h2>
            <p>{approval.value.summary}</p>
            <dl>
              <div><dt>工具</dt><dd>{approval.value.toolName}</dd></div>
              {approval.value.permissions.map((permission, index) => (
                <div key={`${permission.kind}-${index}`}>
                  <dt>{permission.kind}</dt>
                  <dd>{permission.action} · {permission.resource}</dd>
                </div>
              ))}
            </dl>
            <div className="approval-actions">
              <button className="secondary" onClick={() => void decideApproval("CANCEL")}>
                取消任务
              </button>
              <button
                className="danger secondary"
                onClick={() => void decideApproval("DENY")}
              >
                拒绝
              </button>
              <button onClick={() => void decideApproval("APPROVE")}>仅本次允许</button>
            </div>
          </section>
        </div>
      )}
    </main>
  );
}

/** 展示一个持久化 Item；只对模型文本展开权威正文。 */
function ItemCard({ item }: { item: AgentItemView }): React.JSX.Element | null {
  if (item.type === "USER_MESSAGE") {
    return null;
  }
  if (item.type === "MODEL_TEXT") {
    return (
      <article className="message assistant">
        <div className="message-meta">Agent · 已完成</div>
        <div className="message-body">{payloadText(item.payload, "text")}</div>
      </article>
    );
  }
  return (
    <article className={`event-item ${item.type.toLowerCase()}`}>
      <span>{itemLabel(item.type)}</span>
      <small>#{item.sequence}</small>
    </article>
  );
}

/** 展示主进程提供的安全诊断快照。 */
function DiagnosticPanel({
  value,
  onClose,
  onRefresh
}: {
  value?: DiagnosticSnapshot;
  onClose(): void;
  onRefresh(): void;
}): React.JSX.Element {
  return (
    <aside className="diagnostic-panel" aria-label="运行诊断">
      <header>
        <div>
          <strong>运行诊断</strong>
          <small>不包含 Prompt、正文、参数或凭证</small>
        </div>
        <button type="button" className="secondary" onClick={onClose}>关闭</button>
      </header>
      <div className="diagnostic-actions">
        <button type="button" onClick={onRefresh}>刷新诊断</button>
        <button
          type="button"
          className="secondary"
          onClick={() => void window.infinityAgent.copyDiagnosticSummary()}
        >
          复制摘要
        </button>
        <button
          type="button"
          className="secondary"
          onClick={() => void window.infinityAgent.openLogDirectory()}
        >
          打开日志目录
        </button>
      </div>
      {value ? (
        <>
          <dl className="diagnostic-grid">
            <DiagnosticRow label="客户端" value={value.clientVersion} />
            <DiagnosticRow label="App Server" value={value.serverVersion} />
            <DiagnosticRow label="连接" value={statusLabel(value.connectionStatus)} />
            <DiagnosticRow label="启动时间" value={value.startedAt} />
            <DiagnosticRow label="最近协议活动" value={value.lastProtocolActivityAt} />
            <DiagnosticRow label="Provider / Model"
              value={[value.providerId, value.modelId].filter(Boolean).join(" / ")} />
            <DiagnosticRow label="Workspace" value={value.workspaceId} />
            <DiagnosticRow label="Thread" value={value.threadId} />
            <DiagnosticRow label="Turn" value={value.turnId} />
            <DiagnosticRow label="Task / Step"
              value={[value.taskId, value.stepId].filter(Boolean).join(" / ")} />
            <DiagnosticRow label="Attempt / 重试"
              value={`${value.modelAttempt ?? "-"} / ${value.retryCount}`} />
            <DiagnosticRow label="错误分类" value={value.safeErrorKind} />
            <DiagnosticRow label="待处理请求" value={String(value.pendingRequests)} />
            <DiagnosticRow label="最近 Item" value={String(value.latestItemSequence)} />
          </dl>
          <div className="diagnostic-logs">
            {value.recentLogs.map((line, index) => (
              <div key={`${index}:${line}`}>{line}</div>
            ))}
            {value.recentLogs.length === 0 && <p>暂无安全日志。</p>}
          </div>
        </>
      ) : <p className="empty">正在读取诊断信息…</p>}
    </aside>
  );
}

/** 展示诊断字段；缺失字段使用短横线。 */
function DiagnosticRow({ label, value }: { label: string; value?: string }): React.JSX.Element {
  return <div><dt>{label}</dt><dd>{value || "-"}</dd></div>;
}

/** 根据 Turn 状态与最近 Item 提供明确的本地化运行状态。 */
function turnRuntimeLabel(turn: TurnView, items: AgentItemView[]): string {
  const latest = [...items].reverse().find((item) => item.turnId === turn.id);
  if (latest?.type === "MODEL_RETRY") {
    return "重试中";
  }
  if (latest?.type === "APPROVAL_REQUESTED") {
    return "等待审批";
  }
  return {
    CREATED: "已创建",
    QUEUED: "排队中",
    RUNNING: "运行中",
    WAITING_APPROVAL: "等待审批",
    RECOVERING: "恢复中",
    COMPLETED: "已完成",
    ABORTED: "已中断",
    RECONCILIATION_REQUIRED: "等待对账",
    FAILED: "失败",
    CANCELLED: "已取消"
  }[turn.status];
}

/** 判断 Item 是否需要刷新持久化 Turn 状态。 */
function isLifecycleBoundary(type: string): boolean {
  return type === "TURN_STARTED"
    || type === "TURN_COMPLETED"
    || type === "TURN_INTERRUPTED"
    || type === "ERROR"
    || type === "APPROVAL_REQUESTED"
    || type === "APPROVAL_DECIDED";
}

/** 判断供应商与模型组合是否属于服务端目录。 */
function isRegisteredModel(
  models: ModelView[],
  providerId: string,
  modelId: string
): boolean {
  return models.some((model) =>
    model.providerId === providerId && model.modelId === modelId
  );
}

/** 从已脱敏 JSON 载荷读取指定文本。 */
function payloadText(payload: string, key: string): string {
  try {
    const parsed = JSON.parse(payload) as Record<string, unknown>;
    const value = parsed[key];
    return typeof value === "string" ? value : payload;
  } catch {
    return payload;
  }
}

/** 提供持久化事件的中文短标签。 */
function itemLabel(type: string): string {
  return {
    TASK_QUEUED: "任务已排队",
    TASK_STARTED: "任务已启动",
    TURN_STARTED: "Turn 已启动",
    STEP_STARTED: "模型步骤已启动",
    MODEL_REQUEST: "正在请求模型",
    MODEL_RETRY: "模型请求重试",
    APPROVAL_REQUESTED: "等待审批",
    APPROVAL_DECIDED: "审批已处理",
    TURN_COMPLETED: "Turn 已完成",
    TURN_INTERRUPTED: "Turn 已中断",
    ERROR: "执行失败"
  }[type] ?? type.replaceAll("_", " ").toLowerCase();
}

/** 把未知异常转换为有界用户消息。 */
function errorMessage(failure: unknown): string {
  return failure instanceof Error
    ? failure.message.slice(0, 512)
    : "操作失败";
}

/** 提供本地化连接状态。 */
function statusLabel(status: ConnectionStatus): string {
  return {
    starting: "正在启动",
    ready: "已连接",
    stopping: "正在停止",
    stopped: "已停止",
    failed: "连接失败"
  }[status];
}
