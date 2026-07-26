import { FormEvent, useCallback, useEffect, useMemo, useRef, useState } from "react";
import type {
  AgentItemView,
  AppServerNotification,
  AppServerRequest,
  ApprovalView,
  ConnectionStatus,
  ModelDeltaView,
  SubmissionView,
  ThreadReadResult,
  ThreadView,
  TurnStatus,
  TurnView
} from "../shared/protocol";
import { appendDelta, mergeItem } from "./item-buffer";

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
 * Windows 客户端 C2 主界面。
 *
 * <p>页面只保存有界 UI 投影。App Server 和 MySQL 才是会话事实来源，页面重载后按 sequence
 * 重新读取，不依赖 Renderer 内存恢复任务。</p>
 */
export function App(): React.JSX.Element {
  const [status, setStatus] = useState<ConnectionStatus>("starting");
  const [threads, setThreads] = useState<ThreadView[]>([]);
  const [selectedThread, setSelectedThread] = useState<ThreadView>();
  const [turns, setTurns] = useState<TurnView[]>([]);
  const [items, setItems] = useState<AgentItemView[]>([]);
  const [streamingText, setStreamingText] = useState("");
  const [approval, setApproval] = useState<{
    request: AppServerRequest;
    value: ApprovalView;
  }>();
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [createForm, setCreateForm] = useState({
    providerId: "fake",
    modelId: "deterministic-v1",
    workspaceId: "default",
    workingDirectory: "."
  });
  const subscribedThreadId = useRef<string | undefined>(undefined);

  /** 从服务端刷新最近 Thread。 */
  const loadThreads = useCallback(async (): Promise<void> => {
    const values = await window.infinityAgent.request<ThreadView[]>(
      "thread/list",
      { limit: 100 }
    );
    setThreads(values);
  }, []);

  /** 读取并订阅一个 Thread，sequence 用于断线恢复和去重。 */
  const openThread = useCallback(async (thread: ThreadView): Promise<void> => {
    setError("");
    setStreamingText("");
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
    setTurns(result.turns);
    setItems(result.items.slice(-MAXIMUM_RETAINED_ITEMS));
    const lastSequence = result.items.at(-1)?.sequence ?? 0;
    await window.infinityAgent.request(
      "thread/subscribe",
      { threadId: thread.id, afterSequence: lastSequence }
    );
    subscribedThreadId.current = thread.id;
  }, []);

  /** 合并持久化 Item，并使用 sequence 抵御 Outbox 至少一次通知。 */
  const acceptItem = useCallback((item: AgentItemView): void => {
    setItems((current) => {
      return mergeItem(current, item, MAXIMUM_RETAINED_ITEMS);
    });
    if (item.type === "MODEL_TEXT") {
      setStreamingText("");
    }
    if (item.type === "TURN_STARTED"
      || item.type === "TURN_COMPLETED"
      || item.type === "TURN_INTERRUPTED"
      || item.type === "ERROR") {
      // 生命周期边界才重读 Turn，避免每个 token 或工具事件触发数据库查询。
      const thread = selectedThread;
      if (thread) {
        void window.infinityAgent
          .request<ThreadReadResult>(
            "thread/read",
            { threadId: thread.id, afterSequence: item.sequence }
          )
          .then((result) => {
            setSelectedThread(result.thread);
            setTurns(result.turns);
            void loadThreads();
          })
          .catch(() => undefined);
      }
    }
  }, [loadThreads, selectedThread]);

  /** 处理 App Server 通知。 */
  const handleNotification = useCallback((event: AppServerNotification): void => {
    if (event.method === "item/completed") {
      const item = event.params as AgentItemView;
      if (item.threadId === selectedThread?.id) {
        acceptItem(item);
      }
      return;
    }
    if (event.method === "agentMessage/delta") {
      const delta = event.params as ModelDeltaView;
      if (delta.threadId === selectedThread?.id) {
        setStreamingText((current) => appendDelta(current, delta.delta, 200_000));
      }
      return;
    }
    if (event.method === "thread/resyncRequired" && selectedThread) {
      void openThread(selectedThread).catch(() => setError("会话重新同步失败"));
    }
  }, [acceptItem, openThread, selectedThread]);

  /** 处理 App Server 主动审批请求。 */
  const handleServerRequest = useCallback((request: AppServerRequest): void => {
    if (request.method === "item/commandExecution/requestApproval") {
      setApproval({ request, value: request.params as ApprovalView });
    }
  }, []);

  /** 安装连接监听并启动 App Server；解除函数防止 StrictMode 重复监听。 */
  useEffect(() => {
    const removeStatus = window.infinityAgent.onStatus(setStatus);
    const removeNotification = window.infinityAgent.onNotification(handleNotification);
    const removeRequest = window.infinityAgent.onServerRequest(handleServerRequest);
    void window.infinityAgent.start()
      .then(async () => {
        setStatus("ready");
        await loadThreads();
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
  }, [handleNotification, handleServerRequest, loadThreads]);

  const activeTurn = useMemo(
    () => [...turns].reverse().find((turn) =>
      !TERMINAL_TURN_STATUSES.has(turn.status)
    ),
    [turns]
  );

  /** 创建新 Thread 并立即订阅。 */
  const createThread = async (event: FormEvent): Promise<void> => {
    event.preventDefault();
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
      // START 返回后先显示本地输入；后续权威 Turn 读取会覆盖该临时投影。
      if (!activeTurn) {
        setTurns((current) => [...current, {
          id: receipt.turnId,
          threadId: receipt.threadId,
          sequence: current.length + 1,
          status: "QUEUED",
          inputKind: "USER",
          userInput: text,
          createdAt: new Date().toISOString(),
          updatedAt: new Date().toISOString()
        }]);
      }
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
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
  const decideApproval = async (outcome: "APPROVE" | "DENY" | "CANCEL"): Promise<void> => {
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

  const visibleItems = items.slice(-MAXIMUM_RENDERED_ITEMS);

  return (
    <main className="shell">
      <aside className="sidebar">
        <div className="brand">
          <span className="brand-mark">∞</span>
          <div>
            <strong>Infinity Agent</strong>
            <small className={`status ${status}`}>{statusLabel(status)}</small>
          </div>
        </div>

        <form className="create-thread" onSubmit={createThread}>
          <label>
            Provider
            <input
              value={createForm.providerId}
              onChange={(event) => setCreateForm({
                ...createForm,
                providerId: event.target.value
              })}
            />
          </label>
          <label>
            Model
            <input
              value={createForm.modelId}
              onChange={(event) => setCreateForm({
                ...createForm,
                modelId: event.target.value
              })}
            />
          </label>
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
          <button disabled={status !== "ready" || busy}>新建会话</button>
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

        <div className="timeline">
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
                <div className="message-meta">用户 · Turn {turn.sequence}</div>
                <div className="message-body">{turn.userInput}</div>
              </article>
              {visibleItems
                .filter((item) => item.turnId === turn.id)
                .map((item) => <ItemCard item={item} key={item.sequence} />)}
            </section>
          ))}
          {streamingText && (
            <article className="message assistant streaming">
              <div className="message-meta">Agent · 正在生成</div>
              <div className="message-body">{streamingText}</div>
            </article>
          )}
        </div>

        {error && <div className="error-banner">{error}</div>}

        <form className="composer" onSubmit={submitMessage}>
          <textarea
            value={message}
            onChange={(event) => setMessage(event.target.value.slice(0, 100_000))}
            placeholder={activeTurn ? "向当前 Turn 发送纠偏信息…" : "输入任务…"}
            disabled={!selectedThread || status !== "ready"}
            rows={3}
          />
          <div className="composer-actions">
            <span>{activeTurn ? "Steer 当前 Turn" : "启动新 Turn"}</span>
            <button
              disabled={!selectedThread || !message.trim() || status !== "ready" || busy}
            >
              {activeTurn ? "纠偏" : "发送"}
            </button>
          </div>
        </form>
      </section>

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
              <button
                className="secondary"
                onClick={() => void decideApproval("CANCEL")}
              >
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

/** 展示一个持久化 Item；只对模型文本展开正文。 */
function ItemCard({ item }: { item: AgentItemView }): React.JSX.Element | null {
  if (item.type === "USER_MESSAGE") {
    return null;
  }
  if (item.type === "MODEL_TEXT") {
    return (
      <article className="message assistant">
        <div className="message-meta">Agent</div>
        <div className="message-body">{payloadText(item.payload, "text")}</div>
      </article>
    );
  }
  return (
    <article className="event-item">
      <span>{item.type.replaceAll("_", " ").toLowerCase()}</span>
      <small>#{item.sequence}</small>
    </article>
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
