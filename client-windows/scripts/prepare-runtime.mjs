import { cpSync, existsSync, mkdirSync, rmSync } from "node:fs";
import { spawnSync } from "node:child_process";
import path from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

const scriptDirectory = path.dirname(fileURLToPath(import.meta.url));
const clientRoot = path.resolve(scriptDirectory, "..");
const sourceValue = process.env.INFINITY_CLIENT_JAVA_RUNTIME?.trim();
if (!sourceValue) {
  throw new Error(
    "打包前必须通过 INFINITY_CLIENT_JAVA_RUNTIME 指定可再分发的 Windows x64 JRE 根目录"
  );
}

const source = path.resolve(sourceValue);
const javaExecutable = path.join(source, "bin", "java.exe");
if (!existsSync(javaExecutable)) {
  throw new Error(`指定运行时缺少 bin/java.exe：${source}`);
}

// 只接受能实际启动且兼容项目 Java 21 字节码的运行时，不能仅凭目录名判断版本。
const inspection = spawnSync(
  javaExecutable,
  ["-XshowSettings:properties", "-version"],
  { encoding: "utf8", windowsHide: true, timeout: 15_000 }
);
if (inspection.status !== 0 || inspection.error) {
  throw new Error("指定 Java 运行时无法启动");
}
const diagnostic = `${inspection.stdout ?? ""}\n${inspection.stderr ?? ""}`;
const version = /java\.specification\.version\s*=\s*(\d+)/u.exec(diagnostic);
if (!version || Number(version[1]) < 21) {
  throw new Error("客户端 Java 运行时必须为 21 或更高版本");
}

const destination = path.join(clientRoot, "runtime", "windows-x64");
// 目标目录固定在客户端构建目录内，先清理旧运行时可避免升级后残留旧 DLL。
rmSync(destination, { recursive: true, force: true });
mkdirSync(path.dirname(destination), { recursive: true });
cpSync(source, destination, { recursive: true, force: true });

if (!existsSync(path.join(destination, "bin", "java.exe"))) {
  throw new Error("客户端 Java 运行时复制后校验失败");
}

process.stdout.write(`已准备客户端 Java ${version[1]} 运行时。\n`);
