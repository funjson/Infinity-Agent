import { defineConfig } from "vitest/config";

/**
 * 同时执行 Renderer 纯函数与 Electron 主进程无窗口单元测试。
 */
export default defineConfig({
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"]
  }
});
