# App Server 与 Windows 客户端设计

## 1. 目标

本阶段把 Infinity Agent 已有的 Runtime 与控制面暴露给本地富客户端，并交付首个 Windows
客户端。协议与生命周期参考 Codex App Server 的公开设计，不把客户端重新实现成第二套 Agent。

```text
React Renderer
    ↓ 窄 IPC
Electron Main
    ↓ stdio JSONL
Infinity App Server
    ↓ 应用服务端口
Agent Runtime / Store / Worker
```

## 2. Codex 参考语义

| Codex 公开概念 | Infinity 实现 | 说明 |
|---|---|---|
| App Server stdio JSONL | `StdioAppServer` | stdin 每行一个请求，stdout 每行一个响应、通知或服务端请求。 |
| initialize / initialized | `AppServerConnection` 初始化状态机 | 业务请求只在双阶段握手完成后接受。 |
| Thread / Turn / Item | 同名协议投影 | 客户端只读取和发起操作，不修改 Runtime 内部状态。 |
| `model/list` | 脱敏 `ModelView` 目录 | 只枚举当前节点已启用且登记的模型。 |
| Thread 订阅 | `thread/subscribe` 与 Item sequence | 重连时从持久化游标回放，delta 不是恢复事实。 |
| Steer | `turn/steer` | 必须携带预期 Turn ID 和消息 ID，继续走 Runtime Submission Loop。 |
| Interrupt | `turn/interrupt` | 使用 Thread + Turn fence 查找活动 Task，再进入 Runtime 取消流程。 |
| Server Request | 审批主动请求 | 服务端发送带 ID 请求，客户端返回批准、拒绝或取消。 |
| 流式 Agent 消息 | `item/agentMessage/delta` | 仅用于当前模型 Attempt 的实时展示；最终文本以持久化 `MODEL_TEXT` 为准。 |

Codex 富客户端的全部 UI 实现没有作为本项目可复用的公开 Java/Windows 源码提供，因此
Electron、MySQL Outbox 唤醒和 `AppServerBackend` 属于明确的 **Infinity 工程适配**。
这些适配只解决宿主、持久化与语言差异，不改变 Thread、Turn、Item、Steer、Interrupt
和 Approval 的参考语义。

## 3. C1 App Server

### 3.1 请求

```text
initialize
model/list
thread/start
thread/read
thread/list
thread/subscribe
thread/unsubscribe
turn/start
turn/steer
turn/interrupt
```

### 3.2 通知

```text
initialized
shutdown
item/completed
item/agentMessage/delta
thread/resyncRequired
serverRequest/resolved
```

### 3.3 服务端请求

```text
item/commandExecution/requestApproval
```

协议省略 JSON-RPC 的 `jsonrpc` 字段，与 Codex App Server 公开说明保持一致。客户端请求 ID
和服务端请求 ID 使用不同前缀，响应只按 ID 关联，不依赖到达顺序。

## 4. C3 Windows 客户端

客户端包含四个清晰边界：

- Main 进程只管理 BrowserWindow、App Server 子进程和 JSON-RPC 关联；
- Preload 只暴露固定 IPC，不暴露 Node、文件系统、Shell 或任意通道；
- Renderer 只渲染 Thread、Turn、Item、Composer 和 Approval；
- Shared 目录只保存两端都需要的协议类型。

当前 C3 支持服务端模型目录、Thread 新建/列表/读取、Turn START/STEER/INTERRUPT、
Item 时间线、Attempt 隔离的模型文本 delta、明确 Turn 状态、工具审批和本地诊断。
Diff、终端、Worktree、文件浏览和 Subagent 树不在本阶段，
不能用静态占位页面描述成已经实现。

### 4.1 模型 Attempt 与最终事实

Renderer 使用纯函数 Reducer 维护临时流式投影，完整键为：

```text
threadId + turnId + taskId + stepId
+ modelAttempt + outputIndex + contentIndex
```

更高 Attempt 会废弃同一 Step 的旧投影，旧 Attempt 的晚到事件不再进入 UI。单分区 sequence
用于拒绝重复和倒序追加；序号缺口不会被客户端伪造文本填补。`MODEL_RETRY`、`ERROR`、
`TURN_INTERRUPTED` 清理相应投影；`item/completed(MODEL_TEXT)` 是唯一权威最终正文。

这对应 Codex 公开的 Item 生命周期和 delta 语义。Reducer、Electron 与 MySQL 不是 Codex
公开实现的一比一移植，属于 Infinity 的 React/跨进程适配。

### 4.2 模型目录

`model/list` 只返回：

```text
providerId
modelId
protocol
functionTools
parallelToolCalls
strictToolSchema
reasoningStateReplay
```

基础指令、端点、API Key、协议指纹、路由指纹和供应商异常均不进入协议。客户端使用联动下拉框，
按服务端稳定顺序自动选择首项，且在 `thread/start` 前拒绝目录外组合。

### 4.3 诊断与持久日志

Electron 主进程提供有界安全诊断快照，Renderer 只能刷新、复制脱敏摘要和打开主进程固定日志目录。
Java 通过 Logback 同时写 stderr 与 UTF-8 滚动文件，stdout 仍专用于 JSONL。Electron 使用
Node 文件 API 串行追加，不持有常驻句柄。Java 日志总量 64 MB，Electron 32 MB，均最多保留
7 天；日志不是 Thread 或恢复事实来源。

## 5. 并发与恢复边界

- App Server 请求在一个读取线程中按到达顺序解析；
- Runtime Task 继续由现有 Scheduler 和 Harness 异步执行；
- stdout 只有一个有界写线程，防止不同来源的 JSON 行交错；
- 权威 Item 在数据库提交后由 Outbox 唤醒；重复唤醒通过 sequence 去重；
- 模型 delta 在慢客户端下允许丢弃，最终 Item 会纠正 UI；
- 模型重试通过 Attempt 围栏替换临时投影，不把失败请求的部分正文拼入下一次尝试；
- 重连先 `thread/read` 读取最近历史，再用最后 sequence 订阅后续事实；
- 订阅建立时重放最近仍待处理的审批请求，避免审批 Item 已越过游标后无法再次呈现；
- Steer 和 Interrupt 均带 Turn fence，旧 UI 状态不能操作新 Turn。

## 6. 资源与硬件保护不变量

### Java Host

- 输入单行最多 1,048,576 个字符，超长行会排空后拒绝；
- 输出队列固定容量，不允许无限积压；
- stdio EOF 或 shutdown 会关闭 Spring 容器，释放数据库池、定时器和 Runtime 执行器；
- 协议错误只影响当前消息或当前连接，不创建重试风暴；
- App Server 不创建第二套 Task Executor。

### Windows Client

- 单实例、单 JVM 子进程；
- 生产包携带构建时验证过的 Windows x64 JRE，不依赖或修改用户的系统 Java；
- JVM 堆限制为 64—512 MiB，Renderer 老生代限制为 256 MiB；
- 待处理请求最多 256 个，每个请求 30 秒超时；
- UI 内存最多保留 2,000 个 Item，DOM 只渲染最近 500 个；
- stderr 只保留 200 行或 64 KiB 的诊断尾部；
- Java/Electron 文件日志均有容量与保留天数硬上限；
- 关闭先发送 shutdown，三秒后只终止本客户端创建的进程树；
- 所有 IPC 和窗口监听器都有明确生命周期；
- 不继承 AWS、SSH 等无关凭证，不把供应商密钥发送给 Renderer。

这些限制是本地桌面产品的安全边界，不是性能调优默认值。提高上限前必须使用长任务、慢客户端
和异常退出场景测量内存、句柄、线程和子进程数量。

## 7. 尚未实现

- 协议 Schema/TypeScript 自动生成；
- WebSocket 远程传输和远程认证；
- 多窗口、多 App Server 连接；
- Diff、终端、文件预览和 Worktree UI；
- Windows 安装包签名、自动更新和崩溃上报；
- JRE 供应商许可证、SBOM 和安全更新发布流水线；
- Workspace 文件夹选择器与客户端侧可信注册。

这些能力应按 Codex 后续客户端语义逐项实现，不能在 C3 中用临时本地状态或任意 IPC 补齐。
