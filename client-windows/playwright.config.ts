import { defineConfig } from "@playwright/test";

/**
 * Windows Electron 集成测试串行运行，避免多个 JVM 和单实例锁相互竞争。
 */
export default defineConfig({
  testDir: "e2e",
  workers: 1,
  timeout: 90_000,
  expect: {
    timeout: 30_000
  },
  reporter: "list"
});
