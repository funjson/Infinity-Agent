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
├── cancellation   协作式取消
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
| `CancellationSignal` | 模型调用、工具执行和调度等待共同观察的协作式取消接口。 |
| `CancellationRequestedException` | 执行单元观察到取消请求后主动退出时使用的控制流异常。 |

### model

| 类 | 职责 |
|---|---|
| `ModelRef` | 保存任务绑定的 Provider 标识、模型标识和外部协议。 |

### workspace

| 类 | 职责 |
|---|---|
| `WorkspaceRef` | 保存 Thread 绑定的逻辑工作区标识和不含父目录跳转的相对工作目录。 |

### thread 与 turn

| 类 | 职责 |
|---|---|
| `AgentThread` | 可持续接收多个 Turn 的会话聚合，保存 Provider、模型、工作区绑定和会话级状态。 |
| `ThreadStatus` | 定义会话的创建、空闲、运行、恢复、失败和归档状态。 |
| `AgentTurn` | 一次用户输入到 Agent 终止响应之间的持久化轮次。 |
| `TurnStatus` | 定义轮次的创建、运行、恢复、等待、完成、失败、中断等状态。 |

### task

| 类 | 职责 |
|---|---|
| `AgentTask` | 调度器执行的持久化任务，保存 Lease、attempt、步骤进度和模型预算。 |
| `TaskStatus` | 定义任务从创建、排队、运行、恢复到各种终态的完整状态机。 |
| `TaskKind` | 区分普通执行、审查、压缩等可扩展 SessionTask 类型。 |
| `AgentStep` | 一次模型采样及其工具批次，保存步骤快照指纹和 Workspace 版本。 |
| `StepStatus` | 区分模型执行、工具执行、完成、失败和中断状态。 |
| `QueuedInput` | 在安全采样边界注入当前 Turn 的 Steer 输入。 |

### tool

| 类 | 职责 |
|---|---|
| `ToolExecutionRecord` | 工具调用的持久化账本，保存参数原文、参数哈希、派发状态、attempt 和终态。 |
| `ToolExecutionStatus` | 定义 `PLANNED`、`RUNNING`、`SUCCEEDED`、`FAILED`、`ABORTED` 和 `UNKNOWN`。 |

### transcript

| 类 | 职责 |
|---|---|
| `TranscriptEntry` | Provider 无关的模型历史条目，可在重启后重建模型请求。 |
| `TranscriptEntryType` | 区分用户、开发者、助手文本、工具调用和工具结果。 |
| `AgentItem` | 面向客户端、审计和诊断的追加式事件。 |
| `AgentItemType` | 定义任务、步骤、模型、工具、中断、恢复和 Steer 等事件类型。 |

## 6. 关键状态约束

- `TaskStatus` 的终态不能被普通更新覆盖；终态竞争必须通过存储层 CAS 裁决。
- `ToolExecutionStatus.RUNNING` 表示调用已跨过派发边界；执行结果丢失后只能转为 `UNKNOWN`。
- 非幂等工具处于 `UNKNOWN` 时不得自动重放。
- 一个 Thread 同一时刻只允许一个活动 Task。
