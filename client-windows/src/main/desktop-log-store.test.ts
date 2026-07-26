import { mkdtemp, readFile, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import {
  DesktopLogStore,
  safeJavaDiagnosticLine,
  sanitize
} from "./desktop-log-store";

const EIGHT_MEGABYTES = 8 * 1024 * 1024;

describe("DesktopLogStore", () => {
  it("使用UTF-8保存中文并清理凭证与换行", async () => {
    const directory = await mkdtemp(path.join(tmpdir(), "infinity-electron-log-"));
    const store = new DesktopLogStore(directory);
    await store.initialize();

    await store.append(
      "WARN",
      "infinity.desktop.中文异常",
      "apiKey=secret-value\nreason=连接失败"
    );
    await store.flush();

    const value = await readFile(path.join(directory, "electron.log"), "utf8");
    expect(value).toContain("infinity.desktop.中文异常");
    expect(value).toContain("reason=连接失败");
    expect(value).toContain("apiKey=***");
    expect(value).not.toContain("secret-value");
    expect(value.trim().split(/\r?\n/u)).toHaveLength(1);
  });

  it("当前文件达到8MB后轮转且不保留常驻句柄", async () => {
    const directory = await mkdtemp(path.join(tmpdir(), "infinity-electron-rotate-"));
    const current = path.join(directory, "electron.log");
    await writeFile(current, Buffer.alloc(EIGHT_MEGABYTES, 0x61));
    const store = new DesktopLogStore(directory);
    await store.initialize();

    await store.append("INFO", "infinity.desktop.rotated");
    await store.flush();

    expect((await stat(path.join(directory, "electron.1.log"))).size)
      .toBe(EIGHT_MEGABYTES);
    expect((await stat(current)).size).toBeLessThan(EIGHT_MEGABYTES);
  });

  it("诊断清理函数保留中文但拒绝常见密钥形态", () => {
    const value = sanitize("你好，世界\ttoken=abcdef sk-1234567890");

    expect(value).toBe("你好，世界 token=*** ***");
  });

  it("诊断面板只接纳Infinity结构化Java事件", () => {
    const value = safeJavaDiagnosticLine(
      "2026-07-26T00:00:00Z level=INFO agentThreadId=thread-1 "
      + "event=infinity.agent.app_server.started detail=Prompt正文"
    );
    expect(value).toContain("event=infinity.agent.app_server.started");
    expect(value).toContain("agentThreadId=thread-1");
    expect(value).not.toContain("Prompt正文");
    expect(safeJavaDiagnosticLine(
      "org.springframework.SomeException: request body"
    )).toBeUndefined();
  });
});
