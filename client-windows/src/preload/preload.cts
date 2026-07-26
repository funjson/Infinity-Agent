import { contextBridge, ipcRenderer } from "electron";
import type {
  AppServerNotification,
  AppServerRequest,
  ConnectionStatus,
  DiagnosticContextUpdate,
  DiagnosticSnapshot,
  InfinityDesktopApi
} from "../shared/protocol.js";

/**
 * 把主进程能力限制为显式 IPC 方法和可释放监听器。
 */
const api: InfinityDesktopApi = {
  start: () => ipcRenderer.invoke("app-server:start") as Promise<void>,
  stop: () => ipcRenderer.invoke("app-server:stop") as Promise<void>,
  status: () => ipcRenderer.invoke("app-server:status") as Promise<ConnectionStatus>,
  diagnostics: () =>
    ipcRenderer.invoke("app-server:diagnostics") as Promise<DiagnosticSnapshot>,
  reportDiagnosticContext: (update: DiagnosticContextUpdate) =>
    ipcRenderer.invoke("app-server:diagnostic-context", update) as Promise<void>,
  copyDiagnosticSummary: () =>
    ipcRenderer.invoke("app-server:copy-diagnostics") as Promise<void>,
  openLogDirectory: () =>
    ipcRenderer.invoke("app-server:open-log-directory") as Promise<void>,
  request: <T,>(method: string, params: unknown) =>
    ipcRenderer.invoke("app-server:request", method, params) as Promise<T>,
  respond: (
    id: string,
    result?: unknown,
    error?: { code: number; message: string }
  ) => ipcRenderer.invoke("app-server:respond", id, result, error) as Promise<void>,
  onStatus: (listener) => subscribe<ConnectionStatus>("app-server:status", listener),
  onNotification: (listener) =>
    subscribe<AppServerNotification>("app-server:notification", listener),
  onServerRequest: (listener) =>
    subscribe<AppServerRequest>("app-server:server-request", listener)
};

/**
 * 注册一个 Renderer 监听器并返回精确的解除函数，避免页面重载累积监听器。
 */
function subscribe<T>(channel: string, listener: (value: T) => void): () => void {
  const handler = (_event: Electron.IpcRendererEvent, value: T): void => listener(value);
  ipcRenderer.on(channel, handler);
  return () => ipcRenderer.removeListener(channel, handler);
}

contextBridge.exposeInMainWorld("infinityAgent", api);
