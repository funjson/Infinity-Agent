# Windows 客户端

## 1. 模块职责

`client-windows` 是 Infinity Agent 的首个富客户端。它参考 Codex App Server 的公开交互
语义，提供模型目录、Thread 列表、Turn 输入、Steer、Interrupt、Item 时间线、Attempt 隔离的
模型文本增量、人工审批和本地运行诊断。

客户端不实现 Agent Loop，不解析工具参数，不持有 MySQL 连接，也不把 API Key 暴露给
Renderer。

## 2. 架构位置

```text
React Renderer
    ↓ contextBridge IPC
Electron Main
    ↓ stdio JSONL
Infinity App Server
    ↓
Control Plane / Agent Runtime
```

Electron 是 **Infinity 工程适配**。Codex 公共资料说明了 App Server 协议和 Windows 客户端
能力，但没有公开足以确认桌面 UI 框架的完整源码。

## 3. 目录

| 目录 | 职责 |
|---|---|
| `src/main` | 窗口、安全策略、Java 子进程和 JSON-RPC 生命周期 |
| `src/preload` | 通过 `contextBridge` 暴露窄 IPC |
| `src/shared` | Renderer 与 Main 共用的协议类型 |
| `src/renderer` | Thread、纯函数会话 Reducer、时间线、Composer、诊断和 Approval UI |

Electron 沙箱 Preload 不支持直接执行 ESM `import`，因此 `src/preload/preload.cts` 由
TypeScript 输出为 `dist-electron/preload/preload.cjs`。主进程继续使用 ESM；这里的
CommonJS 只用于 Electron 受限 Preload 运行环境，不能通过关闭 `sandbox` 或开启
`nodeIntegration` 替代。主进程每次编译前由 `scripts/clean-main-output.mjs` 清理精确的
`dist-electron` 目录，防止源文件改名后遗留的旧 Preload 进入安装包。

## 4. C3 核心类型

| 类型 | 职责 |
|---|---|
| `AppServerHost` | 管理单 JVM、协议握手、请求关联、超时、关闭和有界诊断快照。 |
| `DesktopLogStore` | 写入最多 32 MB、保留 7 天的 UTF-8 Electron 安全日志；不长期持有句柄。 |
| `conversationReducer` | 以 Thread/Turn/Task/Step/Attempt/输出分区为围栏维护可丢弃 delta，最终正文只接受持久化 `MODEL_TEXT`。 |
| `App` | 加载 `model/list`、管理联动选择、展示 Turn 状态、处理 Steer/Interrupt/Approval 和诊断面板。 |
| `InfinityDesktopApi` | 限制 Renderer 可调用的固定 IPC；不能传入日志目录或任意文件路径。 |

## 5. 消息事实与模型目录

协议版本 2 使用：

```text
item/agentMessage/delta
    ↓ 仅当前 modelAttempt 的临时投影
item/completed(MODEL_TEXT)
    ↓ 权威最终正文
turn/completed
    ↓ Turn 终态
```

delta 的完整身份是：

```text
threadId + turnId + taskId + stepId
+ modelAttempt + outputIndex + contentIndex
```

更高 Attempt 会立即废弃旧尝试；旧 Attempt 的晚到 delta、重复 sequence 和倒序 sequence 都被
忽略。`MODEL_RETRY`、`ERROR`、`TURN_INTERRUPTED` 及失败终态会清理临时正文。`MODEL_TEXT`
建立 Step 终态围栏，Turn 的完成、失败、中断、拒绝和恢复阻断建立 Turn 终态围栏，因此同一
Attempt 的晚到 delta 也不能重新创建幽灵回复。切换 Thread 或重新读取历史时，Reducer 从
持久化 Item 重建，不把 Renderer 内存当作恢复事实。

客户端启动后调用 `model/list`。下拉框只展示服务端已启用且登记的模型，按
`providerId/modelId` 稳定排序；单模型与多模型场景都默认选择第一项。创建 Thread 前再次验证
组合属于当前目录，不保留 `fake/deterministic-v1` 生产默认值。

## 6. 诊断、日志与编码

诊断面板展示连接状态、版本、启动与协议活动时间、Provider、Model、Workspace、
Thread/Turn/Task/Step、Attempt、重试次数、安全错误分类、待处理请求数、最近 Item sequence
和最多 200 行安全日志。用户可以刷新、复制脱敏摘要，或打开主进程固定的日志目录。

日志边界：

- Java App Server：`app-server.log`，单文件 8 MB，总量 64 MB，最多 7 天；
- Electron：`electron.log` 与三个备份，单文件 8 MB，总量 32 MB，最多 7 天；
- 日志只记录生命周期、标识、计数、状态和错误分类，不记录 Prompt、源码、工具原始参数或输出、
  API Key、Token、Secret 与供应商响应正文；
- 诊断面板只接纳带 `infinity.agent.*` 事件名的 Java 结构化日志，第三方
  `stderr` 正文不会进入 Renderer；
- Renderer 不能指定文件路径，删除日志不影响 Thread、恢复或持久化事实。

Java JSONL、Logback、Node 解码和日志文件固定使用 UTF-8。CMD 启动器保持 ASCII/CRLF，
PowerShell 启动脚本保持 UTF-8 BOM；用户诊断不依赖 IDE 控制台代码页。

## 7. 资源与安全边界

- 只允许一个应用实例和一个 JVM 子进程。
- 生产安装包必须携带 Java 21 或更高版本的 Windows x64 JRE，不读取或修改用户的系统 Java。
- JVM 初始堆 64 MiB、最大堆 512 MiB，OOM 时退出而不是持续抖动。
- Renderer V8 老生代限制为 256 MiB。
- JSON-RPC 输入行最多 1,048,576 个字符，输出请求最多 1,048,576 字节，待处理请求最多 256 个。
- UI 最多保留 2,000 个 Item、渲染最近 500 个，避免长任务无限增加 DOM。
- stderr 诊断环形缓存最多 200 行或 64 KiB。
- Java 日志最多 64 MB，Electron 日志最多 32 MB，过期日志最多保留 7 天。
- 所有 IPC 监听器都返回解除函数；窗口重载不会累积监听器。
- 退出时先发送 `shutdown`，三秒后只终止本客户端创建的进程树。
- `contextIsolation=true`、`sandbox=true`、`nodeIntegration=false`，禁用 WebView 和任意导航。
- 子进程只继承系统运行变量、`INFINITY_*`、`MYSQL_*`、模型供应商和 Spring 配置，不继承
  AWS 等无关凭证。

## 8. 开发运行

从仓库根目录一键启动：

```powershell
.\start-windows-client.cmd
```

脚本会启动 MySQL、构建 App Server 和客户端，并在 Electron 退出后停止由本次脚本启动的
MySQL 容器。容器停止不会删除数据库数据。构建阶段限制 JVM 最多使用 4 个处理器、Maven
堆最多 1 GiB、Node 堆最多 512 MiB，避免占满用户机器。需要让 MySQL 在客户端关闭后继续
运行时执行：

```powershell
.\scripts\start-windows-client.ps1 -KeepMySqlRunning
```

如果同名 MySQL 容器由旧版本 Compose 创建，一键脚本会读取该容器 `3306/tcp` 当前真实发布
的宿主端口，并只在本次客户端进程树内设置 `MYSQL_HOST` 和 `MYSQL_PORT`。脚本不会为了端口
差异重建正在运行的容器，也不会修改或删除数据卷。

Control Plane 不会用 Fake 模型替代生产供应商。一键脚本会在构建前检查至少一个
`INFINITY_MODEL_*_ENABLED=true` 的供应商，并验证其 API Key、模型 ID 和可信基础指令变量
是否齐全；错误只显示缺失变量名，不输出变量正文。例如 DeepSeek 需要：

```powershell
$env:INFINITY_MODEL_DEEPSEEK_ENABLED='true'
$env:DEEPSEEK_API_KEY='由本机安全注入'
$env:DEEPSEEK_MODEL='明确选择的模型 ID'
$env:DEEPSEEK_BASE_INSTRUCTIONS='经过审查的可信基础指令'
```

以下命令用于需要分别控制构建和进程的开发场景。

先构建 Java 后端：

```powershell
..\mvnw.cmd -pl control-plane -am package -DskipTests
```

安装并构建客户端：

```powershell
npm.cmd install
npm.cmd run build
```

开发模式分别启动 Vite 与 Electron：

```powershell
npm.cmd run dev:renderer
$env:INFINITY_CLIENT_DEV_URL='http://127.0.0.1:5173'
npm.cmd run dev:electron
```

如果开发环境的 Jar 不在默认位置，通过 `INFINITY_APP_SERVER_JAR` 指定绝对路径。生产打包前
必须先生成 `control-plane-0.10.0-SNAPSHOT.jar`，并为打包脚本指定具备再分发许可的 Windows
x64 JRE 根目录：

```powershell
$env:INFINITY_CLIENT_JAVA_RUNTIME='C:\runtime\jdk-21'
npm.cmd run package:win
```

`prepare-runtime.mjs` 会真实启动该 `java.exe`、校验 Java specification version 不低于 21，
再复制到安装包资源目录。源码仓库不提交 JRE 二进制；选择供应商、许可证审查、SBOM 和安全
更新属于正式发布流程，不能由客户端运行时临时下载。

## 9. 当前 C3 能力

- App Server 协议版本 2 启动、握手、关闭和故障状态。
- 服务端 `model/list` 与 Provider/Model 联动选择。
- Thread 新建、列表、读取和订阅。
- 普通 Turn、Steer 和 Interrupt。
- 持久化 Item 回放、按 Attempt 隔离的实时 delta 和最终 Item 单次渲染。
- 服务端主动 Approval 请求与批准、拒绝、取消。
- 客户端重载后的 Turn 正文和 Item 游标恢复。
- 排队、运行、重试、等待审批、完成、失败和中断状态。
- 持久化日志、运行诊断、复制诊断摘要和打开固定日志目录。

Diff、终端、Worktree、文件预览和 Subagent 树属于后续工作台阶段，不在 C3
范围内。

## 10. 测试

```powershell
npm.cmd test
npm.cmd run build
```

Vitest 覆盖 Attempt 切换、delta 去重、Thread 隔离、最终 Item 替换、中文往返、日志脱敏和
日志轮转。打包验收还应检查重复启动、窗口重载、强制关闭、慢 stdout、无换行大消息、
JVM 崩溃和审批期间退出等资源生命周期场景。

## 11. Electron 开发运行时

`npm ci` 只安装锁定的 JavaScript 依赖。Electron 43 不再依赖 npm 的隐式
`postinstall` 下载运行时，一键启动脚本会调用
`scripts/prepare-electron-runtime.ps1`：

1. 根据锁定的 Electron 版本和本机 Node 架构选择官方 GitHub Release；
2. 使用 Windows `curl.exe` 进行有界重试和断点续传；
3. 使用 Electron npm 包随附的 SHA-256 校验下载文件；
4. 在暂存目录完成解压后原子替换 `node_modules/electron/dist`；
5. 仅在校验及可执行文件检查通过后写入 `path.txt`。

运行时缓存位于 `node_modules/.cache/infinity-agent-electron`，属于客户端依赖缓存，不会进入
源码交付。脚本不使用第三方镜像，低速连接持续 60 秒会中止本次连接并从已有文件继续重试，
单次下载和总重试时间均有硬上限。
