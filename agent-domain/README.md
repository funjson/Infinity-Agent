# agent-domain

## 1. 模块职责

该模块定义 Infinity Agent 的核心领域对象和状态机，不依赖 Spring、数据库、模型 SDK 或日志实现。

领域模型同时服务于：

- Agent Runtime 的状态转移；
- MySQL 持久化；
- 恢复与人工对账；
- 控制面查询；
- 确定性测试。

## 2. 架构位置

```text
control-plane / store-mysql / agent-runtime
                    │
                    ▼
               agent-domain
```

该模块位于依赖关系最底层。任何领域对象都不能反向依赖 Runtime 或基础设施模块。

## 3. 包结构

```text
dev.infinityagent.domain
├── cancellation   协作式取消、取消回调与资源关闭注册
├── model          模型引用
├── task           任务、步骤和输入队列
├── thread         会话聚合
├── tool           工具执行账本
├── transcript     模型历史和生命周期事件
├── turn           用户轮次聚合
└── workspace      Thread 工作区逻辑绑定
```

## 4. 核心聚合关系

```text
AgentThread
    └── AgentTurn
          └── AgentTask
                ├── AgentStep
                ├── ToolExecutionRecord
                ├── TranscriptEntry
                └── AgentItem
```

`TranscriptEntry` 是模型可见历史，`AgentItem` 是客户端和审计可见的生命周期事件，两者不能混为一套数据。`WorkspaceRef` 只保存逻辑标识和相对目录，不允许领域层持有宿主机绝对路径。

## 5. 类说明

### cancellation

| 类 | 职责 |
|---|---|
| `CancellationSignal` | 模型调用、工具执行和调度等待共同观察的协作式取消接口；除主动检查外，还允许阻塞资源注册取消回调。 |
| `CancellationRegistration` | 一次取消回调注册句柄。关闭句柄只撤销尚未触发的回调，不等同于触发任务取消。 |
| `CancellationRequestedException` | 执行单元观察到取消请求后主动退出时使用的控制流异常。 |

取消回调只允许发出快速、幂等、非阻塞的资源关闭请求，不能等待远程任务结束或执行补偿。
宽限期、工具清算和强制终止仍由 Runtime/Harness 所有者调用栈负责。

### model

| 类 | 职责 |
|---|---|
| `ModelRef` | 保存任务绑定的 Provider 与模型标识，并把长度限制固定为 100/200，与持久化列一致。 |
| `TaskModelSnapshot` | 保存 Task 创建时冻结的协议名称、可信基础指令、四个能力位、协议 Profile 与 Provider Route 指纹；不含 API Key、客户端或原始凭证。其安全摘要与指纹源不展开基础指令正文。 |

### workspace

| 类 | 职责 |
|---|---|
| `WorkspaceRef` | 保存 Thread 绑定的逻辑工作区和相对工作目录；长度限制为 100/1024，逻辑路径固定使用 `/`。 |

### thread 与 turn

| 类 | 职责 |
|---|---|
| `AgentThread` | 可持续接收多个 Turn 的会话聚合，保存租户、Provider、模型、工作区绑定和会话级状态。 |
| `TenantRef` | Thread 创建时固定的稳定租户标识；后台任务不能依赖 HTTP ThreadLocal 恢复租户。 |
| `ThreadStatus` | 定义会话的创建、空闲、运行、恢复、失败和归档状态。 |
| `AgentTurn` | 一次显式用户输入或 Runtime 内部 contextual input 到 Agent 终止响应之间的持久化轮次。 |
| `TurnStatus` | 定义轮次的创建、运行、恢复、等待、完成、失败、中断等状态。 |
| `TurnInputKind` | 区分真实 `USER` 输入与 Goal continuation 等 `INTERNAL_CONTEXT`，防止内部控制文本冒充用户消息。 |

### task

| 类 | 职责 |
|---|---|
| `AgentTask` | 调度器执行的持久化任务，保存 Lease、attempt、步骤进度、模型预算和无凭证模型快照；不保存尚未发生采样的工作区修订。 |
| `TaskStatus` | 定义任务从创建、排队、运行、恢复到各种终态的完整状态机。 |
| `TaskKind` | 区分普通执行、审查、压缩等可扩展 SessionTask 类型。 |
| `AgentStep` | 一次模型采样及其工具批次，保存该次采样真实使用的快照指纹和 Workspace 修订。 |
| `StepStatus` | 区分模型执行、工具执行、`FINAL_READY` 恢复检查点、完成、失败和中断状态。 |
| `QueuedInput` | 保存绑定目标 Turn、Task 与 task attempt 的用户或内部 contextual Steer，并记录来源、认领和应用时间。 |
| `InputStatus` | 定义 Steer 收件箱的 `PENDING`、`CLAIMED`、`APPLIED` 三阶段状态。 |

### tool

| 类 | 职责 |
|---|---|
| `ToolExecutionRecord` | 工具调用的持久化账本，分别保存 Task attempt、工具重试 attempt、参数原文、派发状态和终态。 |
| `ToolExecutionStatus` | 定义 `PLANNED`、`RUNNING`、`SUCCEEDED`、`FAILED`、`ABORTED` 和 `UNKNOWN`。 |

### transcript

| 类 | 职责 |
|---|---|
| `TranscriptEntry` | Provider 无关的模型历史条目，可在重启后重建模型请求。 |
| `TranscriptEntryType` | 区分用户原始输入、Runtime 内部上下文、普通上下文片段、开发者约束、助手文本、工具调用和工具结果。 |
| `ProviderStateRef` | 保存 Responses reasoning item 或 Chat `reasoning_content` 的归属、线协议、类型与可回放性，防止跨供应商串用。 |
| `AgentItem` | 面向客户端、审计和诊断的追加式事件。 |
| `AgentItemType` | 定义任务、步骤、模型、工具、审批、历史回滚、中断、恢复、用户 Steer 和 `INTERNAL_CONTEXT_ADDED` 等客户端安全事件类型。 |

## 6. 关键状态约束

- `TaskStatus` 的终态不能被普通更新覆盖；终态竞争必须通过存储层 CAS 裁决。
- `ToolExecutionStatus.RUNNING` 表示调用已跨过派发边界；执行结果丢失后只能转为 `UNKNOWN`。
- 非幂等工具处于 `UNKNOWN` 时不得自动重放。
- 一个 Thread 同一时刻只允许一个活动 Task。
- 旧 Task attempt 的 Transcript、Item、Step 与 Tool 结果不得写入新 attempt。
- Steer 输入应用后保留为 `APPLIED`，不能通过物理删除表示已经消费；`inputKind` 必须从 Inbox
  原样传播到 Transcript 和 Item，内部上下文不能降级成 `USER`。
- Provider State 必须保留 Transcript 原始顺序；只有归属、线协议、状态类型和可回放性均匹配时才能进入下一次模型请求。
- `ModelRef` 与 `WorkspaceRef` 在领域边界再次校验长度，HTTP 校验不能替代非 HTTP 调用的持久化约束。
- `TaskModelSnapshot` 是 Task 的模型执行契约事实；恢复节点只能证明自己兼容，不能用当前目录覆盖该快照。可信基础指令必须按原文冻结，但 `toString()` 与指纹源只能使用脱敏标记或 SHA-256；API Key 不得进入领域对象。
- 动态工作区修订不是 Task 或 Turn 的创建事实。只有在模型采样前捕获并持久化的 `AgentStep.workspaceRevision` 与对应 `WorldStateSnapshot` 才能用于工具执行和恢复校验。
- 取消只允许从未取消转为已取消一次。回调应在取消发生后至多执行一次；注册发生在已经取消的信号上时必须立即执行，以关闭尚在阻塞读取的模型流或其他资源。
- 取消回调由执行边界负责清理，单个回调失败不得阻止其他回调接收取消。回调正文和失败消息不得进入结构化日志。

基础指令正文属于可信配置层，不是普通 Transcript 消息，也不是仓库项目指令。V8 前任务没有该事实，
恢复时必须失败关闭，不能从当前配置补写。`TaskModelSnapshotSecurityTest` 验证正文不会进入安全摘要，
同时正文变化仍会改变执行契约指纹。
