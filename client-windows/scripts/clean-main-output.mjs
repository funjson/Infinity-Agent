import { rmSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const scriptDirectory = path.dirname(fileURLToPath(import.meta.url));
const clientRoot = path.resolve(scriptDirectory, "..");
const mainOutput = path.resolve(clientRoot, "dist-electron");

// TypeScript 不会主动删除源文件改名后留下的旧产物。每次主进程编译前清理精确输出目录，
// 避免 preload.js 等已废弃文件进入安装包或误导运行态排查。
if (path.dirname(mainOutput) !== clientRoot || path.basename(mainOutput) !== "dist-electron") {
  throw new Error(`拒绝清理客户端主进程输出目录以外的路径：${mainOutput}`);
}
rmSync(mainOutput, { recursive: true, force: true });
