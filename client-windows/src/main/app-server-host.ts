import { ChildProcessWithoutNullStreams, spawn } from "node:child_process";
import { existsSync } from "node:fs";
import path from "node:path";
import { StringDecoder } from "node:string_decoder";
import { app } from "electron";
import type {
  AgentItemView,
  AppServerNotification,
  AppServerRequest,
  ConnectionStatus,
  DiagnosticContextUpdate,
  DiagnosticSnapshot
} from "../shared/protocol.js";
import {
  DesktopLogStore,
  safeJavaDiagnosticLine,
  sanitize
} from "./desktop-log-store.js";

const MAXIMUM_LINE_CHARACTERS = 1_048_576;
const MAXIMUM_PENDING_REQUESTS = 256;
const REQUEST_TIMEOUT_MILLIS = 30_000;
const GRACEFUL_SHUTDOWN_MILLIS = 3_000;
const MAXIMUM_DIAGNOSTIC_LINES = 200;
const MAXIMUM_DIAGNOSTIC_CHARACTERS = 65_536;

/**
 * 允许 Renderer 调用的固定 App Server 方法。
 *
 * Renderer 即使被不可信内容影响，也不能借 IPC 调用未审查的内部方法。
 */
const ALLOWED_METHODS = new Set([
  "thread/start",
  "model/list",
  "thread/read",
  "thread/list",
  "thread/subscribe",
  "thread/unsubscribe",
  "turn/start",
  "turn/steer",
  "turn/interrupt"
]);

/**
 * 管理 Java App Server 子进程、JSON-RPC 关联和所有连接资源。
 */
export class AppServerHost {
  private child?: ChildProcessWithoutNullStreams;
  private statusValue: ConnectionStatus = "stopped";
  private startPromise?: Promise<void>;
  private stopPromise?: Promise<void>;
  private requestSequence = 0;
  private stdoutBuffer = "";
  private stderrBuffer = "";
  private stdoutDecoder = new StringDecoder("utf8");
  private stderrDecoder = new StringDecoder("utf8");
  private readonly pending = new Map<string, PendingRequest>();
  private readonly diagnostics: string[] = [];
  private diagnosticCharacters = 0;
  private writeChain: Promise<void> = Promise.resolve();
  private logStore?: DesktopLogStore;
  private startedAt?: string;
  private lastProtocolActivityAt?: string;
  private serverVersion?: string;
  private diagnosticContext: DiagnosticContextUpdate = {};
  private turnId?: string;
  private taskId?: string;
  private stepId?: string;
  private modelAttempt?: number;
  private retryCount = 0;
  private safeErrorKind?: string;
  private latestItemSequence = 0;

  /** 由主进程安装的状态监听器。 */
  onStatus: (status: ConnectionStatus) => void = () => undefined;

  /** 由主进程安装的通知监听器。 */
  onNotification: (event: AppServerNotification) => void = () => undefined;

  /** 由主进程安装的服务端请求监听器。 */
  onServerRequest: (request: AppServerRequest) => void = () => undefined;

  /**
   * 启动 Java 进程并完成 initialize/initialized 握手。
   *
   * 并发调用共享同一个 Promise，避免双击启动创建多个 JVM。
   */
  start(): Promise<void> {
    if (this.statusValue === "ready") {
      return Promise.resolve();
    }
    if (this.startPromise) {
      return this.startPromise;
    }
    this.startPromise = this.startInternal().finally(() => {
      this.startPromise = undefined;
    });
    return this.startPromise;
  }

  /** 返回当前连接状态。 */
  status(): ConnectionStatus {
    return this.statusValue;
  }

  /** 返回不含 Prompt、正文、参数或凭证的有界诊断快照。 */
  diagnosticsSnapshot(): DiagnosticSnapshot {
    return {
      clientVersion: app.getVersion(),
      serverVersion: this.serverVersion,
      connectionStatus: this.statusValue,
      startedAt: this.startedAt,
      lastProtocolActivityAt: this.lastProtocolActivityAt,
      ...this.diagnosticContext,
      turnId: this.turnId,
      taskId: this.taskId,
      stepId: this.stepId,
      modelAttempt: this.modelAttempt,
      retryCount: this.retryCount,
      safeErrorKind: this.safeErrorKind,
      pendingRequests: this.pending.size,
      latestItemSequence: this.latestItemSequence,
      recentLogs: [...this.diagnostics]
    };
  }

  /** 接收 Renderer 当前选择的安全标识，不接受文件路径或业务正文。 */
  reportDiagnosticContext(update: DiagnosticContextUpdate): void {
    this.diagnosticContext = {
      providerId: safeIdentifier(update.providerId),
      modelId: safeIdentifier(update.modelId),
      workspaceId: safeIdentifier(update.workspaceId),
      threadId: safeIdentifier(update.threadId)
    };
  }

  /** 返回主进程固定的日志目录；Renderer 无法覆盖该路径。 */
  logDirectory(): string {
    return resolveLogDirectory();
  }

  /** 确保固定日志目录存在。 */
  async ensureLogDirectory(): Promise<void> {
    if (!this.logStore) {
      this.logStore = new DesktopLogStore(resolveLogDirectory());
    }
    await this.logStore.initialize();
  }

  /** 向白名单方法发送有超时和容量上限的 JSON-RPC 请求。 */
  async request<T>(method: string, params: unknown): Promise<T> {
    if (!ALLOWED_METHODS.has(method)) {
      throw new Error(`客户端不允许调用方法 ${method}`);
    }
    if (this.statusValue !== "ready") {
      throw new Error("App Server 尚未就绪");
    }
    return this.requestInternal<T>(method, params);
  }

  /** 回答服务端主动请求；当前用于人工审批。 */
  async respond(
    id: string,
    result?: unknown,
    error?: { code: number; message: string }
  ): Promise<void> {
    if (this.statusValue !== "ready") {
      throw new Error("App Server 尚未就绪");
    }
    const message = error ? { id, error } : { id, result };
    await this.enqueueWrite(message);
  }

  /** 启动真实子进程。 */
  private async startInternal(): Promise<void> {
    this.setStatus("starting");
    this.startedAt = new Date().toISOString();
    this.retryCount = 0;
    this.safeErrorKind = undefined;
    this.latestItemSequence = 0;
    this.logStore = new DesktopLogStore(resolveLogDirectory());
    await this.logStore.initialize();
    await this.recordDiagnostic("INFO", "infinity.desktop.app_server.starting");
    // 每次启动都建立全新的解码器和写入链，旧进程失败不能污染后续显式重启。
    this.stdoutBuffer = "";
    this.stderrBuffer = "";
    this.stdoutDecoder = new StringDecoder("utf8");
    this.stderrDecoder = new StringDecoder("utf8");
    this.writeChain = Promise.resolve();
    const jarPath = resolveBackendJar();
    if (!existsSync(jarPath)) {
      this.setStatus("failed");
      throw new Error(`找不到 App Server：${jarPath}`);
    }

    const javaCommand = resolveJavaCommand();
    const javaArguments = [
      "-Xms64m",
      "-Xmx512m",
      "-XX:+ExitOnOutOfMemoryError",
      "-Dfile.encoding=UTF-8",
      "-Dlogging.config=classpath:logback-app-server.xml",
      "-jar",
      jarPath,
      "--infinity.app-server.enabled=true",
      "--spring.main.web-application-type=none",
      "--spring.main.banner-mode=off"
    ];

    const child = spawn(javaCommand, javaArguments, {
      cwd: path.dirname(jarPath),
      env: buildBackendEnvironment(this.logStore.logDirectory()),
      windowsHide: true,
      shell: false,
      stdio: ["pipe", "pipe", "pipe"]
    });
    this.child = child;
    this.installChildListeners(child);

    await waitForSpawn(child);
    try {
      const initialized = await this.requestInternal<{
        serverVersion: string;
        protocolVersion: number;
      }>("initialize", {
        clientInfo: {
          name: "infinity-agent-windows",
          version: app.getVersion()
        },
        protocolVersion: 2
      });
      this.serverVersion = initialized.serverVersion;
      await this.enqueueWrite({ method: "initialized", params: {} });
      this.setStatus("ready");
      await this.recordDiagnostic(
        "INFO",
        "infinity.desktop.app_server.ready",
        `protocolVersion=${initialized.protocolVersion}`
      );
    } catch (failure) {
      await this.recordDiagnostic(
        "ERROR",
        "infinity.desktop.app_server.start_failed",
        `errorType=${errorType(failure)}`
      );
      await this.stop();
      this.setStatus("failed");
      throw failure;
    }
  }

  /** 安装一次性子进程监听器；退出时统一清理所有待完成请求。 */
  private installChildListeners(child: ChildProcessWithoutNullStreams): void {
    child.stdout.on("data", (chunk: Buffer) => this.consumeStdout(chunk));
    child.stderr.on("data", (chunk: Buffer) => this.consumeStderr(chunk));
    child.on("error", () => {
      void this.recordDiagnostic(
        "ERROR",
        "infinity.desktop.app_server.process_error",
        "errorType=ChildProcessError"
      );
      this.setStatus("failed");
      this.rejectPending(new Error("App Server 子进程启动失败"));
    });
    child.once("exit", (code) => {
      const expected = this.statusValue === "stopping";
      this.child = undefined;
      this.stdoutBuffer = "";
      this.stderrBuffer = "";
      this.stdoutDecoder.end();
      this.stderrDecoder.end();
      this.rejectPending(new Error("App Server 已退出"));
      this.setStatus(expected || code === 0 ? "stopped" : "failed");
      void this.recordDiagnostic(
        expected || code === 0 ? "INFO" : "ERROR",
        "infinity.desktop.app_server.exited",
        `exitCode=${code ?? "unknown"} expected=${expected}`
      );
    });
  }

  /** 增量切分 stdout JSONL，并对无换行恶意输出设置硬上限。 */
  private consumeStdout(chunk: Buffer): void {
    this.stdoutBuffer += this.stdoutDecoder.write(chunk);
    if (this.stdoutBuffer.length > MAXIMUM_LINE_CHARACTERS
      && !this.stdoutBuffer.includes("\n")) {
      this.failProtocol("App Server 输出行超过允许大小");
      return;
    }
    let newline = this.stdoutBuffer.indexOf("\n");
    while (newline >= 0) {
      const line = this.stdoutBuffer.slice(0, newline).replace(/\r$/, "");
      this.stdoutBuffer = this.stdoutBuffer.slice(newline + 1);
      if (line.length > MAXIMUM_LINE_CHARACTERS) {
        this.failProtocol("App Server 输出行超过允许大小");
        return;
      }
      if (line.trim()) {
        this.handleMessageLine(line);
      }
      newline = this.stdoutBuffer.indexOf("\n");
    }
  }

  /** 解析一条 App Server 消息并分派响应、通知或服务端请求。 */
  private handleMessageLine(line: string): void {
    this.lastProtocolActivityAt = new Date().toISOString();
    let message: Record<string, unknown>;
    try {
      message = JSON.parse(line) as Record<string, unknown>;
    } catch {
      this.failProtocol("App Server 返回了非法 JSON");
      return;
    }
    const method = typeof message.method === "string" ? message.method : undefined;
    const id = typeof message.id === "string" || typeof message.id === "number"
      ? String(message.id)
      : undefined;
    if (method && id) {
      this.onServerRequest({ id, method, params: message.params });
      return;
    }
    if (method) {
      const notification = { method, params: message.params };
      this.observeNotification(notification);
      this.onNotification(notification);
      return;
    }
    if (!id) {
      this.failProtocol("App Server 响应缺少 id");
      return;
    }
    const pending = this.pending.get(id);
    if (!pending) {
      return;
    }
    this.pending.delete(id);
    clearTimeout(pending.timeout);
    if (message.error) {
      pending.reject(new Error(safeErrorMessage(message.error)));
    } else {
      pending.resolve(message.result);
    }
  }

  /** 按完整行保存 Java 自身的结构化安全日志，忽略第三方任意 stderr 正文。 */
  private consumeStderr(chunk: Buffer): void {
    this.stderrBuffer += this.stderrDecoder.write(chunk);
    if (this.stderrBuffer.length > MAXIMUM_LINE_CHARACTERS
      && !this.stderrBuffer.includes("\n")) {
      // 没有换行的异常输出不进入内存诊断，避免第三方进程无限增长缓冲区。
      this.stderrBuffer = "";
      return;
    }
    let newline = this.stderrBuffer.indexOf("\n");
    while (newline >= 0) {
      const line = this.stderrBuffer.slice(0, newline).replace(/\r$/, "");
      this.stderrBuffer = this.stderrBuffer.slice(newline + 1);
      const normalized = safeJavaDiagnosticLine(line);
      if (normalized) {
        this.appendDiagnosticLine(normalized);
      }
      newline = this.stderrBuffer.indexOf("\n");
    }
  }

  /** 发送内部握手请求；调用方仍受总待处理容量限制。 */
  private requestInternal<T>(method: string, params: unknown): Promise<T> {
    if (this.pending.size >= MAXIMUM_PENDING_REQUESTS) {
      return Promise.reject(new Error("客户端待处理请求过多"));
    }
    const id = `client:${++this.requestSequence}`;
    return new Promise<T>((resolve, reject) => {
      const timeout = setTimeout(() => {
        this.pending.delete(id);
        void this.recordDiagnostic(
          "WARN",
          "infinity.desktop.app_server.request_timeout",
          `method=${sanitize(method)}`
        );
        reject(new Error(`请求 ${method} 超时`));
      }, REQUEST_TIMEOUT_MILLIS);
      timeout.unref();
      this.pending.set(id, {
        resolve: (value) => resolve(value as T),
        reject,
        timeout
      });
      this.enqueueWrite({ id, method, params }).catch((failure: unknown) => {
        const pending = this.pending.get(id);
        if (pending) {
          clearTimeout(pending.timeout);
          this.pending.delete(id);
          pending.reject(failure);
        }
      });
    });
  }

  /** 串行写入 stdin，并正确等待 Node 背压。 */
  private enqueueWrite(message: unknown): Promise<void> {
    const line = `${JSON.stringify(message)}\n`;
    this.writeChain = this.writeChain.then(() => this.writeLine(line));
    return this.writeChain;
  }

  /** 写入一条 JSONL 消息。 */
  private async writeLine(line: string): Promise<void> {
    const child = this.child;
    if (!child || child.stdin.destroyed) {
      throw new Error("App Server 输入流不可用");
    }
    if (Buffer.byteLength(line, "utf8") > MAXIMUM_LINE_CHARACTERS) {
      throw new Error("客户端请求超过允许大小");
    }
    if (child.stdin.write(line, "utf8")) {
      this.lastProtocolActivityAt = new Date().toISOString();
      return;
    }
    await new Promise<void>((resolve, reject) => {
      const onDrain = (): void => {
        cleanup();
        this.lastProtocolActivityAt = new Date().toISOString();
        resolve();
      };
      const onError = (): void => {
        cleanup();
        reject(new Error("App Server 输入流写入失败"));
      };
      const cleanup = (): void => {
        child.stdin.off("drain", onDrain);
        child.stdin.off("error", onError);
      };
      child.stdin.once("drain", onDrain);
      child.stdin.once("error", onError);
    });
  }

  /** 协议损坏时终止连接，避免继续解释不可信字节。 */
  private failProtocol(message: string): void {
    void this.recordDiagnostic(
      "ERROR",
      "infinity.desktop.app_server.protocol_failed",
      `reason=${sanitize(message)}`
    );
    this.rejectPending(new Error(message));
    void this.stop();
  }

  /** 拒绝并清理全部待处理 Promise。 */
  private rejectPending(failure: Error): void {
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timeout);
      pending.reject(failure);
    }
    this.pending.clear();
  }

  /**
   * 优雅关闭子进程；超时后只终止当前创建的进程树。
   */
  stop(): Promise<void> {
    if (this.stopPromise) {
      return this.stopPromise;
    }
    this.stopPromise = this.stopInternal().finally(() => {
      this.stopPromise = undefined;
    });
    return this.stopPromise;
  }

  /** 执行关闭通知、管道结束和有限等待。 */
  private async stopInternal(): Promise<void> {
    const child = this.child;
    if (!child) {
      this.setStatus("stopped");
      return;
    }
    this.setStatus("stopping");
    await this.recordDiagnostic("INFO", "infinity.desktop.app_server.stopping");
    try {
      await this.enqueueWrite({ method: "shutdown", params: {} });
    } catch {
      // 子进程已经失联时继续进入进程终止路径。
    }
    child.stdin.end();
    const exited = await waitForExit(child, GRACEFUL_SHUTDOWN_MILLIS);
    if (!exited && child.pid) {
      terminateOwnedProcessTree(child);
      const treeExited = await waitForExit(child, 1_500);
      if (!treeExited) {
        // taskkill 不可用或被本机策略阻止时，至少终止客户端直接创建的 JVM。
        child.kill();
        const directExited = await waitForExit(child, 1_000);
        if (!directExited) {
          this.setStatus("failed");
          throw new Error("无法终止 App Server 子进程");
        }
      }
    }
    this.rejectPending(new Error("App Server 已停止"));
    await this.recordDiagnostic("INFO", "infinity.desktop.app_server.stopped");
    await this.logStore?.flush();
  }

  /** 从协议通知中更新关联标识、重试计数和安全错误分类。 */
  private observeNotification(notification: AppServerNotification): void {
    if (notification.method === "item/agentMessage/delta") {
      const delta = notification.params as {
        turnId?: unknown;
        taskId?: unknown;
        stepId?: unknown;
        modelAttempt?: unknown;
      };
      this.turnId = safeIdentifier(delta.turnId);
      this.taskId = safeIdentifier(delta.taskId);
      this.stepId = safeIdentifier(delta.stepId);
      this.modelAttempt = typeof delta.modelAttempt === "number"
        ? delta.modelAttempt
        : this.modelAttempt;
      return;
    }
    if (notification.method !== "item/completed") {
      return;
    }
    const item = notification.params as AgentItemView;
    this.latestItemSequence = Math.max(this.latestItemSequence, item.sequence ?? 0);
    this.turnId = safeIdentifier(item.turnId);
    this.taskId = safeIdentifier(item.taskId);
    this.stepId = safeIdentifier(item.stepId);
    if (item.type === "MODEL_RETRY") {
      this.retryCount += 1;
      this.safeErrorKind = safePayloadClassification(item.payload);
    } else if (item.type === "ERROR") {
      this.safeErrorKind = safePayloadClassification(item.payload) ?? "RUNTIME_ERROR";
    } else if (item.type === "MODEL_TEXT" || item.type === "TURN_COMPLETED") {
      this.safeErrorKind = undefined;
    }
  }

  /** 同时写入有界内存尾部和 Electron 持久化日志。 */
  private async recordDiagnostic(
    level: "INFO" | "WARN" | "ERROR",
    event: string,
    detail = ""
  ): Promise<void> {
    const line = `${new Date().toISOString()} level=${level} event=${sanitize(event)}`
      + (detail ? ` detail=${sanitize(detail)}` : "");
    this.appendDiagnosticLine(line);
    await this.logStore?.append(level, event, detail);
  }

  /** 将一条安全日志加入最近 200 行有界缓冲。 */
  private appendDiagnosticLine(line: string): void {
    const normalized = line.slice(0, 2_048);
    this.diagnostics.push(normalized);
    this.diagnosticCharacters += normalized.length;
    while (this.diagnostics.length > MAXIMUM_DIAGNOSTIC_LINES
      || this.diagnosticCharacters > MAXIMUM_DIAGNOSTIC_CHARACTERS) {
      const removed = this.diagnostics.shift();
      this.diagnosticCharacters -= removed?.length ?? 0;
    }
  }

  /** 更新状态并通知 BrowserWindow。 */
  private setStatus(status: ConnectionStatus): void {
    if (this.statusValue === status) {
      return;
    }
    this.statusValue = status;
    this.onStatus(status);
  }
}

/** 保存一个待关联的 JSON-RPC 请求。 */
interface PendingRequest {
  resolve(value: unknown): void;
  reject(reason: unknown): void;
  timeout: NodeJS.Timeout;
}

/** 等待 Node 报告子进程已成功生成。 */
function waitForSpawn(child: ChildProcessWithoutNullStreams): Promise<void> {
  return new Promise((resolve, reject) => {
    child.once("spawn", resolve);
    child.once("error", reject);
  });
}

/** 有界等待子进程退出。 */
function waitForExit(
  child: ChildProcessWithoutNullStreams,
  timeoutMillis: number
): Promise<boolean> {
  if (child.exitCode !== null) {
    return Promise.resolve(true);
  }
  return new Promise((resolve) => {
    const timeout = setTimeout(() => {
      cleanup();
      resolve(false);
    }, timeoutMillis);
    const onExit = (): void => {
      cleanup();
      resolve(true);
    };
    const cleanup = (): void => {
      clearTimeout(timeout);
      child.off("exit", onExit);
    };
    child.once("exit", onExit);
  });
}

/**
 * 终止本 Host 创建的进程树，防止 JVM 或其直接子进程在窗口退出后泄漏。
 */
function terminateOwnedProcessTree(child: ChildProcessWithoutNullStreams): void {
  const pid = child.pid;
  if (!pid) {
    return;
  }
  const taskkill = spawn(
    "taskkill.exe",
    ["/PID", String(pid), "/T", "/F"],
    { windowsHide: true, shell: false, stdio: "ignore" }
  );
  // 某些精简 Windows 环境可能没有 taskkill；错误由直接 JVM 终止回退处理。
  taskkill.once("error", () => undefined);
  taskkill.unref();
}

/** 解析开发或安装包中的后端 Jar。 */
function resolveBackendJar(): string {
  const configured = process.env.INFINITY_APP_SERVER_JAR?.trim();
  if (configured) {
    return path.resolve(configured);
  }
  if (app.isPackaged) {
    return path.join(process.resourcesPath, "backend", "infinity-agent.jar");
  }
  return path.resolve(
    app.getAppPath(),
    "..",
    "control-plane",
    "target",
    "control-plane-0.10.0-SNAPSHOT.jar"
  );
}

/**
 * 解析客户端拥有的 Java 运行时。
 *
 * 生产安装包只允许使用随应用分发的运行时，避免依赖或修改用户机器的 Java 配置。
 */
function resolveJavaCommand(): string {
  if (app.isPackaged) {
    return path.join(process.resourcesPath, "runtime", "bin", "java.exe");
  }
  const configured = process.env.INFINITY_APP_SERVER_JAVA?.trim();
  if (configured) {
    return path.resolve(configured);
  }
  const javaHome = process.env.JAVA_HOME?.trim();
  if (javaHome) {
    return path.join(javaHome, "bin", "java.exe");
  }
  return "java";
}

/**
 * 只向后端传递运行所需系统变量和 Infinity/模型配置，避免无关凭证扩散到子进程。
 */
function buildBackendEnvironment(logDirectory: string): NodeJS.ProcessEnv {
  const allowedExact = new Set([
    "PATH",
    "Path",
    "JAVA_HOME",
    "USERPROFILE",
    "APPDATA",
    "LOCALAPPDATA",
    "PROGRAMDATA",
    "ProgramData",
    "TEMP",
    "TMP",
    "SystemRoot",
    "ComSpec",
    "HOMEDRIVE",
    "HOMEPATH",
    "LANG"
  ]);
  const allowedPrefixes = [
    "INFINITY_",
    "MYSQL_",
    "OPENAI_",
    "DEEPSEEK_",
    "GLM_",
    "KIMI_",
    "VLLM_",
    "SPRING_"
  ];
  const result: NodeJS.ProcessEnv = {};
  for (const [key, value] of Object.entries(process.env)) {
    if (value !== undefined
      && (allowedExact.has(key)
        || allowedPrefixes.some((prefix) => key.startsWith(prefix)))) {
      result[key] = value;
    }
  }
  // Java 与 Electron 使用同一主进程确定的目录；Renderer 不能传入任意宿主路径。
  result.INFINITY_APP_LOG_DIR = logDirectory;
  return result;
}

/** 返回当前客户端实例固定的日志目录。 */
function resolveLogDirectory(): string {
  return path.join(app.getPath("userData"), "logs");
}

/** 只接受短标识进入诊断快照，其他类型按缺失处理。 */
function safeIdentifier(value: unknown): string | undefined {
  return typeof value === "string" && value.length > 0
    ? value.slice(0, 256)
    : undefined;
}

/** 从已脱敏 Item 载荷中提取稳定错误分类，不保留正文。 */
function safePayloadClassification(payload: unknown): string | undefined {
  if (typeof payload !== "string" || payload.length > 65_536) {
    return undefined;
  }
  try {
    const value = JSON.parse(payload) as Record<string, unknown>;
    for (const key of ["errorKind", "kind", "classification", "failureKind"]) {
      const candidate = value[key];
      if (typeof candidate === "string" && /^[A-Z0-9_]+$/u.test(candidate)) {
        return candidate.slice(0, 128);
      }
    }
  } catch {
    // Item 载荷损坏不能影响协议；诊断只放弃错误分类，不保存原始内容。
  }
  return undefined;
}

/** 返回不会泄露异常消息的类型名。 */
function errorType(failure: unknown): string {
  return failure instanceof Error
    ? failure.constructor.name.slice(0, 128)
    : "UnknownError";
}

/** 从未知 JSON-RPC 错误中提取有界客户端消息。 */
function safeErrorMessage(error: unknown): string {
  if (typeof error !== "object" || error === null) {
    return "App Server 请求失败";
  }
  const message = (error as { message?: unknown }).message;
  return typeof message === "string"
    ? message.slice(0, 512)
    : "App Server 请求失败";
}
