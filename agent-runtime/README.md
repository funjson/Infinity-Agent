# agent-runtime

## 1. 模块职责

该模块是 Infinity Agent 的核心，负责把模型采样、工具调用、持久化状态和控制面操作编排为可中断、可恢复、可审计的长期任务。

当前 Runtime 重点对齐 Codex 的以下设计思想：

- Submission Loop：同一 Thread 的输入和中断有序分发；
- SessionTask：不同工作流共享统一生命周期外壳；
- Turn/Step Loop：每次模型采样使用固定上下文快照；
- Tool Harness：工具并行、派发边界、终态 CAS 和异常分类；
- Rollout/Transcript：通过追加式历史恢复模型可见状态；
- Cancellation：协作式取消、宽限期和强制终止；
- Recovery：根据 Lease、工具幂等性和未知副作用恢复任务。

## 2. 架构位置

```text
Control Plane
      │
      ▼
AgentRuntime API
      │
      ▼
SessionSubmissionLoop
      │
      ▼
AgentTaskScheduler ─── Task Lease / Heartbeat
      │
      ▼
AgentHarness
      │
      ▼
SessionTask / RegularSessionTask
      │
      ├── StepContextFactory
      ├── ModelInvocationRuntime
      └── ToolCallRuntime
                │
                └── ToolExecutionGate / Tool Ledger
```

## 3. 包结构

```text
dev.infinityagent.runtime
├── api           对控制面公开的 Runtime 门面
├── cancellation  取消令牌和中断原因
├── config        Runtime 限制和预算
├── event         安全事件载荷
├── exception     Runtime 稳定异常
├── harness       SessionTask 生命周期与 Agent Loop
├── model         模型调用和 Transcript 映射
├── recovery      崩溃恢复和人工对账
├── scheduler     有界调度、Lease 和心跳
├── step          Turn、世界状态和工具目录快照
├── store         持久化端口及内存实现
├── submission    Thread 级提交循环和 Steer
├── support       哈希和可测试等待抽象
└── tool          工具 Harness、并行栅栏和注册表
```

## 4. 核心流程

### 4.1 新输入与 Steer

```text
submitTurn
    ↓
SessionSubmissionLoop（同一 Thread 串行）
    ↓
是否存在活动任务？
    ├── 是：条件写入 QueuedInput，作为 Steer
    └── 否：创建 Turn/Task，提交 Scheduler
```

### 4.2 普通任务循环

```text
Scheduler 获取 Lease
    ↓
Harness CAS：Task → RUNNING
    ↓
恢复未完成 Tool Batch
    ↓
吸收 Steer 输入
    ↓
捕获 StepContextSnapshot
    ↓
先持久化精确 WorldStateSnapshot
    ↓
仅把变化 Section 注入 Transcript
    ↓
模型采样
    ↓
持久化文本和 Tool Call
    ↓
ToolCallRuntime 并行/排他执行
    ↓
按模型原始顺序写 Tool Result
    ↓
继续采样或终结 Turn
```

### 4.3 中断

```text
写 Task=INTERRUPTING
    ↓
触发本地 CancellationSignal
    ↓
等待协作式清理宽限期
    ↓
仍未完成则取消执行线程
    ↓
PLANNED Tool → ABORTED
RUNNING Tool → UNKNOWN
    ↓
持久化中断标记
    ↓
CAS：Task → ABORTED
```

### 4.4 崩溃恢复

```text
扫描过期 Lease
    ↓
CAS 抢占恢复权并增加 attempt
    ↓
遗留 RUNNING Tool → UNKNOWN
    ↓
存在非幂等 UNKNOWN？
    ├── 是：RECONCILIATION_REQUIRED
    └── 否：重新排队，逐调用安全重放
```

## 5. 类说明

### api

| 类 | 职责 |
|---|---|
| `AgentRuntime` | 创建 Thread/Turn/Task，管理 Thread 级 Submission Loop，并提供提交、中断和恢复入口。 |
| `RunTurnCommand` | 用户提交轮次时使用的命令对象。 |
| `RunTurnResult` | 任务完成、失败、中断或对账后的稳定返回对象。 |

### cancellation

| 类 | 职责 |
|---|---|
| `CancellationTokenSource` | 同时承担取消触发者和 `CancellationSignal` 观察者，保存稳定中断原因。 |
| `TaskAbortReason` | 区分用户中断、远端中断、Lease 丢失、关闭和重启中断。 |
| `ToolAbortSummary` | 统计中断时派发前取消与派发后未知的工具数量。 |

### config 与 event

| 类 | 职责 |
|---|---|
| `AgentHarnessConfig` | 保存最大步骤、任务并发、队列容量、Lease、取消宽限期和模型重试参数。 |
| `EventPayloads` | 生成不包含提示词、源码和工具正文的安全 JSON 事件载荷。 |

### exception

| 类 | 职责 |
|---|---|
| `FatalToolExecutionException` | 工具破坏 Runtime 不变量，当前任务必须失败。 |
| `MaximumStepsExceededException` | Agent 超出步骤预算。 |
| `ReconciliationRequiredException` | 外部副作用无法确认，需要人工对账。 |
| `TaskLeaseUnavailableException` | 当前节点未获得任务独占 Lease。 |

### harness

| 类 | 职责 |
|---|---|
| `AgentHarness` | 统一任务启动、成功、失败、中断和对账终态，并以 CAS 解决并发终态竞争。 |
| `SessionTask` | 可扩展工作流接口，对应普通执行、审查、压缩等任务类型。 |
| `RegularSessionTask` | 实现模型—工具—观察循环、Steer 安全点和未完成工具批次恢复。 |
| `SessionTaskResult` | SessionTask 正常退出时交给 Harness 的最终文本。 |
| `TaskExecutionContext` | 向 SessionTask 提供存储、步骤工厂、模型运行时、工具运行时和时钟。 |

### model

| 类 | 职责 |
|---|---|
| `ModelInvocationRuntime` | 执行模型调用、分类可重试异常、实施指数退避并记录事件。 |
| `TranscriptMapper` | 把持久化 Transcript 重建为 Provider 无关消息。 |

### scheduler

| 类 | 职责 |
|---|---|
| `AgentTaskScheduler` | 有界准入、全局并发限制、任务 Lease、心跳、跨节点中断和资源释放。 |
| `TaskHandle` | 统一表示本地可等待任务和远端分离任务。 |
| `ActiveTaskHandle` | 描述 Thread 当前活动 Task、Turn 和句柄。 |

### submission

| 类 | 职责 |
|---|---|
| `SessionSubmissionLoop` | 使用单线程队列串行化一个 Thread 的提交和中断操作。 |
| `SubmissionDisposition` | 表示输入启动了新任务还是被注入为 Steer。 |
| `SubmissionReceipt` | 返回 submission、Thread、Turn、Task 和任务句柄。 |

### step

| 类 | 职责 |
|---|---|
| `StepContextFactory` | 捕获或恢复单次模型采样的固定环境和工具目录。 |
| `StepContextSnapshot` | 保存 Turn、世界状态、工具目录、步骤号和综合指纹。 |
| `TurnContextSnapshot` | 固定模型、预算、并行策略、任务 attempt 和 Thread 的 `WorkspaceRef`。 |
| `WorldStateProvider` | 提供 Workspace、项目规则、Git 状态和环境分区来源。 |
| `WorldStateSectionSnapshot` | 保存稳定 Section ID、比较状态、模型文本和分区指纹。 |
| `WorldStateSnapshot` | 保存 Workspace 修订号、有序世界状态分区和整体指纹。 |
| `WorldStateDiff` | 只渲染新增、变化或删除分区，避免重复注入稳定上下文。 |
| `ToolCatalogProvider` | 提供每次采样可见的工具集合。 |
| `ToolCatalogSnapshot` | 固定工具定义和真实工具实现的一致视图。 |

### tool

| 类 | 职责 |
|---|---|
| `ToolCallRuntime` | 工具账本、身份校验、派发边界、超时、中断、终态 CAS 和结果排序。 |
| `ToolExecutionGate` | 使用公平读写锁实现并行安全工具共享执行、排他工具全局屏障。 |
| `ToolRegistry` | 注册工具并生成稳定目录哈希。 |
| `ToolBatchResult` | 保存按模型调用顺序排列的工具结果。 |

### recovery、store 与 support

| 类 | 职责 |
|---|---|
| `TaskRecoveryCoordinator` | 扫描失效 Lease，根据工具幂等性选择重放、中断补偿或人工对账。 |
| `AgentStateStore` | 定义 Thread、Turn、Task、Step、Transcript、Item、Tool Ledger、Lease 和输入队列的持久化端口。 |
| `InMemoryAgentStateStore` | 线程安全的内存实现，用于离线验收和单元测试。 |
| `Hashing` | 提供稳定 SHA-256 指纹。 |
| `Sleeper` | 抽象模型重试等待，便于测试替换。 |

## 6. 核心不变量

1. 一个 Thread 同时只有一个活动 Task。
2. 每个 Step 使用同一份工具目录和世界状态快照，并在模型请求前持久化。
3. 工具执行前必须先持久化 `PLANNED`，派发时 CAS 为 `RUNNING`。
4. 并行工具可以乱序完成，但结果必须按模型调用顺序回填。
5. `RUNNING` 工具失去结果后只能变为 `UNKNOWN`。
6. 非幂等 `UNKNOWN` 不得自动恢复。
7. 任务终态由持久化 CAS 裁决，进程内锁不能替代数据库原子更新。
8. 中断请求优先于晚到的成功或失败结果。


## 7. 阶段四 Context Harness

阶段四把世界状态从单一文本升级为稳定分区：

```text
security-boundary
workspace
project-instructions
git-status
repository-tools
```

首步全量注入，后续步骤根据上一已完成步骤的快照只注入变化分区。进程在模型请求期间崩溃时，恢复器仍能查询该 Step 实际使用的世界状态，判断是否可以续接、重新采样或阻断漂移。
