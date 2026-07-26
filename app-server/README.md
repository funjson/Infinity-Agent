# App Server

## 1. 模块职责

`app-server` 是 Agent Runtime 与本地富客户端之间的协议边界。它参考 Codex App
Server 的公开语义，提供初始化协商、模型目录、Thread/Turn 操作、Item 通知、模型增量和人工审批。

本模块不实现 Agent Loop，不直接访问 MySQL，也不持有模型凭证。实际业务操作通过
`AppServerBackend` 端口交给控制面的应用服务完成。

## 2. 架构位置

```text
Windows Client
    ↓ stdio JSONL
StdioAppServer
    ↓ AppServerBackend
Control Plane Application Service
    ↓
Agent Runtime / Store / Worker
```

本地第一阶段只支持 stdio。远程 WebSocket、TLS 和远程认证尚未实现，不能把 stdio
连接暴露为网络服务。

## 3. 包结构

| 包 | 职责 |
|---|---|
| `protocol` | JSON-RPC 消息、初始化、Thread、Turn、审批和 Item 投影 |
| `server` | 请求路由、订阅、服务端审批请求和连接状态 |
| `transport` | 有界行读取、单写线程和 stdio 生命周期 |
| `spi` | 控制面需要实现的业务端口 |

## 4. 核心类型

| 类型 | 职责 |
|---|---|
| `AppServerConnection` | 管理单连接初始化状态、请求路由、Thread 订阅、模型 delta 和服务端审批请求。 |
| `StdioAppServer` | 在当前线程阻塞读取 stdin，并在 EOF、shutdown 或异常时统一关闭连接。 |
| `BoundedLineReader` | 有界读取 UTF-8 JSONL；超长消息会被完整排空后拒绝，防止下一行错位。 |
| `JsonLineWriter` | 通过单个有界写线程序列化 stdout；可靠事件背压，非事实 delta 可以丢弃。 |
| `ProtocolLineTooLongException` | 表示单条协议行超过内存安全上限。 |
| `AppServerException` | 携带稳定 JSON-RPC 错误码，不向客户端暴露内部异常正文。 |
| `AppServerBackend` | 隔离协议与控制面应用服务、Store 和 Runtime 的业务端口。 |
| `ClientInfo` | 客户端名称和版本。 |
| `InitializeParams` | 初始化请求及协议版本。 |
| `InitializeResult` | 服务端版本、平台和能力协商结果。 |
| `ModelListResult` | `model/list` 的稳定目录页；C3 暂无分页，`nextCursor` 固定为空。 |
| `ModelView` | 仅包含 Provider、Model、协议和客户端所需能力的脱敏模型投影。 |
| `ModelCapabilitiesView` | 函数工具、并行工具、严格工具 Schema 和推理状态回放能力。 |
| `ThreadStartParams` | 新 Thread 的供应商、模型和工作区输入。 |
| `ThreadReadParams` | 带 Item 游标的 Thread 读取输入。 |
| `ThreadListParams` | 有界 Thread 列表输入。 |
| `ThreadSubscriptionParams` | Thread 订阅及断线续传游标。 |
| `ThreadView` | 客户端安全的 Thread 投影。 |
| `ThreadReadResult` | Thread、Turn 和最近 Item 的组合读取结果。 |
| `TurnStartParams` | 新 Turn 用户输入。 |
| `TurnSteerParams` | 带目标 Turn fence 和幂等消息标识的 Steer 输入。 |
| `TurnInterruptParams` | 带目标 Turn fence 的中断输入。 |
| `TurnView` | 客户端安全的 Turn 投影。 |
| `SubmissionView` | START 或 STEER 的异步提交回执。 |
| `AgentItemView` | 持久化 Item 的客户端安全投影。 |
| `ModelDeltaView` | 非恢复事实的实时模型文本增量；完整身份包括 Task、Step、Attempt、输出索引与内容索引。 |
| `PermissionView` | 审批界面展示的权限种类、动作和资源。 |
| `ApprovalView` | 服务端主动审批请求的客户端投影。 |
| `ApprovalDecisionParams` | 客户端审批结果和可选授权范围。 |

## 5. 核心流程

```text
initialize
    ↓
initialized
    ↓
model/list
    ↓
thread/start 或 thread/list
    ↓
thread/subscribe
    ↓
turn/start
    ↓
item/completed 与 item/agentMessage/delta
    ↓
turn/completed
```

请求处理在单个连接读取线程中按到达顺序执行。Runtime 任务仍由现有调度器异步执行；
App Server 不再创建第二套任务调度器。

## 6. 资源边界

- 单条输入不超过 1,048,576 个字符，防止无换行输入耗尽内存。
- 待发送消息使用固定容量队列，不允许客户端读取过慢形成无限缓存。
- 只有一个写线程可以写 stdout，避免 JSON 行交错。
- 模型 delta 在队列饱和时可以丢弃；持久化 Item 无法可靠发送时关闭连接，客户端重连后按
  sequence 回放。
- 协议版本 2 不保留旧 `agentMessage/delta` 分支；客户端必须使用
  `item/agentMessage/delta`，并以 `item/completed` 中的 `MODEL_TEXT` 裁决最终正文。
- 建立订阅时从最近 Item 恢复仍处于等待状态的审批，断线不会永久丢失服务端请求。
- 关闭连接时终止写线程、清空审批关联并释放所有订阅。

## 7. Codex 对齐与 Infinity 适配

- `model/list`、`Thread/Turn/Item`、初始化握手、stdio JSONL、Steer、Interrupt、
  `item/agentMessage/delta` 和服务端审批请求对应 Codex App Server 的公开协议语义。
- MySQL Item 游标、Outbox 唤醒和 `AppServerBackend` 是 Infinity 的跨进程工程适配，
  不描述为 Codex 原生实现。

## 8. 测试

```text
./mvnw -pl app-server -am test
```

测试重点包括初始化前拒绝请求、协议版本 2、脱敏模型目录、中文 JSONL 往返、输出与内容索引、
输入上限、订阅回放、慢客户端背压和连接关闭后的资源释放。
