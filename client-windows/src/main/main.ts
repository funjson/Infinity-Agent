import path from "node:path";
import { BrowserWindow, app, ipcMain, shell } from "electron";
import { AppServerHost } from "./app-server-host.js";

const host = new AppServerHost();
let mainWindow: BrowserWindow | undefined;

/**
 * 创建安全的单窗口 Renderer。
 */
function createWindow(): void {
  const window = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 960,
    minHeight: 640,
    show: false,
    backgroundColor: "#101113",
    webPreferences: {
      // Electron 沙箱 Preload 不支持直接执行 ESM import。使用 .cts 输出 CommonJS，
      // 不能通过关闭 sandbox 或 nodeIntegration 绕过该进程安全边界。
      preload: path.join(app.getAppPath(), "dist-electron", "preload", "preload.cjs"),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
      webviewTag: false
    }
  });
  mainWindow = window;

  // Renderer 不能任意导航到外部页面，也不能创建带 Node 权限的新窗口。
  window.webContents.on("will-navigate", (event, url) => {
    const developmentUrl = process.env.INFINITY_CLIENT_DEV_URL;
    const allowed = developmentUrl ? url.startsWith(developmentUrl) : url.startsWith("file:");
    if (!allowed) {
      event.preventDefault();
    }
  });
  window.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith("https://")) {
      void shell.openExternal(url);
    }
    return { action: "deny" };
  });

  host.onStatus = (status) => window.webContents.send("app-server:status", status);
  host.onNotification = (notification) =>
    window.webContents.send("app-server:notification", notification);
  host.onServerRequest = (request) =>
    window.webContents.send("app-server:server-request", request);

  const developmentUrl = process.env.INFINITY_CLIENT_DEV_URL;
  if (developmentUrl) {
    void window.loadURL(developmentUrl);
  } else {
    void window.loadFile(path.join(app.getAppPath(), "dist-renderer", "index.html"));
  }
  window.once("ready-to-show", () => window.show());
  window.once("closed", () => {
    if (mainWindow === window) {
      mainWindow = undefined;
    }
  });
}

/**
 * 注册窄 IPC 接口。所有方法最终仍由 AppServerHost 白名单校验。
 */
function registerIpc(): void {
  ipcMain.handle("app-server:start", () => host.start());
  ipcMain.handle("app-server:stop", () => host.stop());
  ipcMain.handle("app-server:status", () => host.status());
  ipcMain.handle(
    "app-server:request",
    (_event, method: string, params: unknown) => host.request(method, params)
  );
  ipcMain.handle(
    "app-server:respond",
    (
      _event,
      id: string,
      result?: unknown,
      error?: { code: number; message: string }
    ) => host.respond(id, result, error)
  );
}

const singleInstance = app.requestSingleInstanceLock();
if (!singleInstance) {
  app.quit();
} else {
  app.commandLine.appendSwitch("js-flags", "--max-old-space-size=256");
  app.on("second-instance", () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) {
        mainWindow.restore();
      }
      mainWindow.focus();
    }
  });
  app.whenReady().then(() => {
    registerIpc();
    createWindow();
  });
  app.on("before-quit", (event) => {
    if (host.status() !== "stopped" && host.status() !== "stopping") {
      event.preventDefault();
      void host.stop().finally(() => app.quit());
    }
  });
  app.on("window-all-closed", () => app.quit());
}
