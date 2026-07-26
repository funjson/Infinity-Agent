import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { _electron as electron, expect, test } from "@playwright/test";

const RUN_ELECTRON_E2E = process.env.RUN_ELECTRON_E2E === "true";

test.describe("Windows客户端C3", () => {
  test.skip(
    !RUN_ELECTRON_E2E,
    "设置 RUN_ELECTRON_E2E=true 并准备 App Server、MySQL 与模型目录后运行"
  );

  test("真实Electron窗口完成App Server握手、模型目录和诊断交互", async () => {
    const userData = await mkdtemp(path.join(tmpdir(), "infinity-electron-e2e-"));
    const application = await electron.launch({
      args: [
        path.resolve("."),
        `--user-data-dir=${userData}`
      ],
      env: {
        ...process.env
      }
    });
    try {
      const window = await application.firstWindow();
      await expect(window.getByText("已连接", { exact: true })).toBeVisible();

      const provider = window.locator("select").nth(0);
      const model = window.locator("select").nth(1);
      await expect(provider).not.toHaveValue("");
      await expect(model).not.toHaveValue("");

      await window.getByRole("button", { name: "诊断" }).click();
      await expect(window.getByRole("complementary", { name: "运行诊断" }))
        .toBeVisible();
      await expect(window.getByText("不包含 Prompt、正文、参数或凭证"))
        .toBeVisible();
    } finally {
      await application.close();
      await rm(userData, { recursive: true, force: true });
    }
  });
});
