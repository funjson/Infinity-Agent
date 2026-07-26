import {
  appendFile,
  mkdir,
  readdir,
  rename,
  stat,
  unlink
} from "node:fs/promises";
import path from "node:path";

const MAXIMUM_FILE_BYTES = 8 * 1024 * 1024;
const MAXIMUM_TOTAL_BYTES = 32 * 1024 * 1024;
const MAXIMUM_HISTORY_DAYS = 7;
const MAXIMUM_BACKUP_FILES = 3;
const MAXIMUM_LINE_CHARACTERS = 2_048;

/**
 * 使用 Node 内置文件 API 保存 Electron 主进程安全日志。
 *
 * <p>该实现不长期持有文件句柄，每次写入都通过有界串行链完成。窗口关闭后不会遗留
 * 写线程或打开句柄；四个 8 MB 文件共同构成 32 MB 总量上限。</p>
 */
export class DesktopLogStore {
  private readonly currentFile: string;
  private writeChain: Promise<void> = Promise.resolve();

  /** 创建固定日志目录下的轮转日志。 */
  constructor(private readonly directory: string) {
    this.currentFile = path.join(directory, "electron.log");
  }

  /** 返回由主进程决定的日志目录。 */
  logDirectory(): string {
    return this.directory;
  }

  /** 确保日志目录存在，并删除超过七天的旧日志。 */
  async initialize(): Promise<void> {
    await mkdir(this.directory, { recursive: true });
    await this.removeExpiredFiles();
    await this.enforceTotalLimit();
  }

  /**
   * 追加一条不含业务正文的结构化安全日志。
   *
   * @param level 日志级别
   * @param event 稳定事件名
   * @param detail 只允许标识、计数、状态和错误分类
   */
  append(level: "INFO" | "WARN" | "ERROR", event: string, detail = ""): Promise<void> {
    const safeEvent = sanitize(event);
    const safeDetail = sanitize(detail);
    const line = [
      new Date().toISOString(),
      `level=${level}`,
      `event=${safeEvent}`,
      safeDetail ? `detail=${safeDetail}` : ""
    ].filter(Boolean).join(" ") + "\n";
    this.writeChain = this.writeChain.then(() => this.writeLine(line));
    return this.writeChain;
  }

  /** 等待已经排队的写入完成，不创建常驻资源。 */
  flush(): Promise<void> {
    return this.writeChain;
  }

  /** 在串行链内执行容量检查和 UTF-8 追加。 */
  private async writeLine(line: string): Promise<void> {
    await mkdir(this.directory, { recursive: true });
    const currentSize = await fileSize(this.currentFile);
    if (currentSize + Buffer.byteLength(line, "utf8") > MAXIMUM_FILE_BYTES) {
      await this.rotate();
    }
    await appendFile(this.currentFile, line, { encoding: "utf8" });
    await this.enforceTotalLimit();
  }

  /** 先删除最旧备份，再从高序号向低序号重命名，避免覆盖仍需保留的文件。 */
  private async rotate(): Promise<void> {
    await removeIfPresent(this.backupFile(MAXIMUM_BACKUP_FILES));
    for (let index = MAXIMUM_BACKUP_FILES - 1; index >= 1; index -= 1) {
      await renameIfPresent(this.backupFile(index), this.backupFile(index + 1));
    }
    await renameIfPresent(this.currentFile, this.backupFile(1));
  }

  /** 删除超过保留天数的 Electron 日志。 */
  private async removeExpiredFiles(): Promise<void> {
    const deadline = Date.now() - MAXIMUM_HISTORY_DAYS * 24 * 60 * 60 * 1_000;
    for (const file of await this.logFiles()) {
      const information = await stat(file);
      if (information.mtimeMs < deadline) {
        await removeIfPresent(file);
      }
    }
  }

  /**
   * 兜底执行总量限制。
   *
   * <p>正常轮转已经把总量限制在 32 MB；该分支处理旧版本遗留文件或异常中断后超限，
   * 只删除最旧备份，当前文件始终保留。</p>
   */
  private async enforceTotalLimit(): Promise<void> {
    const files = await Promise.all((await this.logFiles()).map(async (file) => ({
      file,
      information: await stat(file)
    })));
    let total = files.reduce((sum, value) => sum + value.information.size, 0);
    for (const value of files
      .filter((entry) => entry.file !== this.currentFile)
      .sort((left, right) => left.information.mtimeMs - right.information.mtimeMs)) {
      if (total <= MAXIMUM_TOTAL_BYTES) {
        break;
      }
      await removeIfPresent(value.file);
      total -= value.information.size;
    }
  }

  /** 返回当前目录中的固定 Electron 日志文件，不跟随外部路径。 */
  private async logFiles(): Promise<string[]> {
    const names = await readdir(this.directory).catch(() => []);
    return names
      .filter((name) => /^electron(?:\.\d+)?\.log$/u.test(name))
      .map((name) => path.join(this.directory, name));
  }

  /** 返回指定备份序号对应路径。 */
  private backupFile(index: number): string {
    return path.join(this.directory, `electron.${index}.log`);
  }
}

/** 清理换行和常见凭证形态，并设置单行长度上限。 */
export function sanitize(value: string): string {
  return value
    .replace(/[\r\n\t]+/gu, " ")
    .replace(/\bsk-[A-Za-z0-9_-]{8,}\b/gu, "***")
    .replace(/\b(api[-_]?key|token|secret)=\S+/giu, "$1=***")
    .slice(0, MAXIMUM_LINE_CHARACTERS);
}

/**
 * 过滤 Java stderr 中可进入客户端诊断面板的日志。
 *
 * <p>Spring 或第三方库的任意异常正文可能包含端点、请求片段或环境信息，因此只能接纳
 * 通过 InfinityLogger 产生、带稳定事件名的结构化日志。完整 Java 日志仍由 Logback
 * 写入固定目录，诊断面板只展示这个更窄的安全投影。</p>
 */
export function safeJavaDiagnosticLine(value: string): string | undefined {
  const normalized = value.replace(/[\r\n\t]+/gu, " ").slice(0, 8_192);
  const event = readSafeLogField(normalized, "event");
  if (!event || !/^infinity\.agent\.[A-Za-z0-9_.-]+$/u.test(event)) {
    return undefined;
  }
  const timestamp = /^\d{4}-\d{2}-\d{2}T[^\s]{1,40}/u.exec(normalized)?.[0];
  const fields = [
    timestamp,
    fieldToken("level", readSafeLogField(normalized, "level")),
    `event=${event}`,
    fieldToken("traceId", readSafeLogField(normalized, "traceId")),
    fieldToken("agentThreadId", readSafeLogField(normalized, "agentThreadId")),
    fieldToken("turnId", readSafeLogField(normalized, "turnId")),
    fieldToken("taskId", readSafeLogField(normalized, "taskId")),
    fieldToken("stepId", readSafeLogField(normalized, "stepId")),
    fieldToken("toolCallId", readSafeLogField(normalized, "toolCallId")),
    fieldToken("errorType", readSafeLogField(normalized, "errorType"))
  ];
  // detail 即使由 InfinityLogger 约束为安全元数据，也不进入 Renderer；需要时查看文件日志。
  return fields.filter(Boolean).join(" ");
}

/** 从结构化日志读取一个只含标识字符的字段。 */
function readSafeLogField(value: string, name: string): string | undefined {
  const match = new RegExp(
    `(?:^|\\s)${name}=([A-Za-z0-9_.:@+-]{1,256})(?:\\s|$)`,
    "u"
  ).exec(value);
  return match?.[1];
}

/** 把可选日志字段转换为稳定键值片段。 */
function fieldToken(name: string, value?: string): string | undefined {
  return value && value !== "-" ? `${name}=${value}` : undefined;
}

/** 返回文件大小，不存在时视为零。 */
async function fileSize(file: string): Promise<number> {
  return stat(file).then((value) => value.size).catch(() => 0);
}

/** 删除存在的文件；不存在属于正常轮转状态。 */
async function removeIfPresent(file: string): Promise<void> {
  await unlink(file).catch((failure: NodeJS.ErrnoException) => {
    if (failure.code !== "ENOENT") {
      throw failure;
    }
  });
}

/** 仅在源文件存在时重命名。 */
async function renameIfPresent(source: string, target: string): Promise<void> {
  await rename(source, target).catch((failure: NodeJS.ErrnoException) => {
    if (failure.code !== "ENOENT") {
      throw failure;
    }
  });
}
