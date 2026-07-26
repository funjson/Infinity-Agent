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
SessionTask / RegularSessionTask / ReviewSessionTask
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
├── goal          Goal 使用量生命周期扩展端口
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

阶段 11/12 新增但仍保持 Runtime 基础设施解耦的类型：

- `ReviewSessionTask`：Codex ReviewTask 对应的独立 SessionTask，复用可靠普通循环；
- `ModelUsageListener`：供应商正常终态后的用量通知 SPI；
- `RuntimeTelemetry`：模型 attempt 的轻量观测 SPI，Runtime 不依赖 Micrometer；
- REVIEW 的工具过滤由 `ToolRegistry` 根据 `TaskKind` 完成，只保留只读且排除协作与远端
  MCP 工具。Codex 明确关闭 Web Search 与协作；额外排除 MCP 是在统一副作用字段无法证明
  远端只读工具无网络/凭证依赖时采用的 Infinity 安全适配。

Subagent 根树和 Mailbox 位于独立 `agent-collaboration` 模块。Runtime 只把每个子 Agent 当作
普通完整 Thread/Turn 运行，不在核心循环中增加通用多 Agent 分支。

## 4. 核心流程

### 4.1 显式 START 与 STEER

```text
submitTurn(RunTurnCommand)
    ↓
SessionSubmissionLoop（同一 Thread 串行）
    ↓
是否存在活动任务？
    ├── 是：ActiveTurnExistsException，不改变输入语义
    └── 否：在 Active Turn 事务中原子创建 Turn/Task/生命周期事件 → STARTED

steerTurn(SteerTurnCommand.expectedTurnId)
    ↓
SessionSubmissionLoop（与 START/INTERRUPT 同队列排序）
    ↓
当前活动 Turn 是否仍等于 expectedTurnId？
    ├── 否：SteerTargetMismatchException
    └── 是：按 task attempt 条件写入持久化 Inbox → STEERED
```

`SessionSubmissionLoop` 只在 `processSubmit` / `processInterrupt` 消息边界完成一次
`CompletableFuture`。START、STEER、并发冲突和补偿分支均以普通同步返回值表达，深层方法
不能持有或提前完成调用方 Future。这里的 Future 是“提交决策回执”，不是 Agent Task 的
执行 Future；Task 生命周期由 `AgentTaskScheduler` 的 `TaskHandle` 单独表示。

`submitTurn` 与 `steerTurn` 是两个显式协议入口，对齐 Codex `turn/start` 与 `turn/steer`。
Runtime 不做关键词意图识别，也不会因为随机 UUID“查不到”而决定 Steer；`expectedTurnId`
来自客户端已经观察到的活动 Turn，是防止晚到输入串入新 Turn 的 fencing token。两个入口最终
进入同一个 Thread Submission Loop，因此与 Interrupt 和终态之间仍只有一条可解释排序路径。

`AgentRuntime.runTurn` 仅供模块测试与嵌入式诊断同步等待本地 Future，不属于生产控制面协议，
也不能等待其他 Runtime 节点拥有的任务。生产入口只调用 `submitTurn` 并消费持久化回执与事件。

新 Turn 不会在创建 Task 时抢先写入初始 Transcript。第一个模型步骤先固定 World State，
再在同一事务中按 `CONTEXT → fresh USER/INTERNAL_CONTEXT` 写入模型历史。并发到达的 pending Steer 在 fresh
input 完成首次采样前保持 `PENDING`；这对应 Codex `can_drain_pending_input` 的顺序语义。

Task 创建阶段也不会预捕获 Workspace Revision。动态世界状态只在实际 Step 开始时捕获一次，
随后与 Step 在模型请求前原子持久化。未完成 Step 恢复时重新捕获当前世界状态和工具目录，
只有哈希、工具目录与该 Step 已持久化的 Workspace Revision 全部一致时才允许续接工具批次。

单 JVM 的 Submission Loop 只能串行本节点输入，不能阻止另一 JVM 同时判断“没有活动任务”。
Store 以 `ActiveTaskConflictException` 显式返回 Active Turn 槽位裁决；Runtime 重读胜出 Task
并返回 `ActiveTurnExistsException`，绝不把普通 START 自动改写为 Steer。不得解析数据库异常
文本，也不得把连接失败、约束损坏或其他持久化异常转换为并发冲突。

`infinity.agent.input.steered` 只记录 messageId、Thread、Turn、Task 和本地所有权，不记录
用户或内部上下文正文。

### 4.2 普通任务循环

```text
Scheduler 获取 Lease
    ↓
Harness CAS：Task → RUNNING
    ↓
恢复未完成 Step（含 Tool Batch 与 FINAL_READY）
    ↓
fresh input 已完成首次采样？
    ├── 否：暂不领取 Steer
    └── 是：认领并原子应用 Steer（PENDING → CLAIMED → APPLIED）
    ↓
捕获 StepContextSnapshot
    ↓
原子持久化 Step、精确 WorldStateSnapshot 与上下文变化
    ↓
仅把变化 Section 注入 Transcript
    ↓
ModelInvocationRuntime 打开 ModelResponseStream
    ↓
逐条拉取类型化事件
    ├── 文本/工具参数 delta：只交给安全观察器
    ├── Output Item Completed：按供应商顺序暂存权威完成项
    └── Completed/Terminated：形成一次归一化 ModelStep
    ↓
按原始顺序分类文本、Provider State 与 Tool Call
    ↓
把同一次模型响应的文本、私有状态和全部 Tool Call 作为一个批次持久化
    ↓
先把整批 Tool Call 写入 PLANNED 账本
    ↓
逐项完成参数级 Policy 与 Approval 恢复
    ├── 需要审批：Task → WAITING_APPROVAL，本批次尚未创建执行 Future
    ├── 拒绝：形成模型可见失败结果
    └── 全部裁决完成：允许项才进入执行边界
    ↓
ToolCallRuntime 按并行/排他契约执行允许项
    ↓
派发前以 CAS 把 Tool Ledger 从 PLANNED 改为 RUNNING
    ↓
AgentTool（本地只读/Runtime 状态）或独立 Worker（文件、进程）执行
    ↓
按模型原始顺序写 Tool Result
    ↓
继续采样或终结 Turn
```

工具授权采用“整批先裁决、再创建执行 Future”的顺序。如果批次中任一调用需要用户审批，
Harness 会持久化 `WAITING_APPROVAL` 并退出当前执行，而不会让同一批次中已经通过检查的副作用工具
抢先运行。批准只改变 Policy 决策，不能扩大 Sandbox、工作区路径或网络能力。恢复时审批请求使用
Task attempt、Step、Tool Call、参数哈希、Workspace Revision 与权限配置指纹生成稳定标识，防止把旧批准
复用到参数或执行环境已经变化的新调用。

`RUNNING` 是 Infinity 在 `AgentTool.execute` 前写入的保守派发边界：此时独立 Worker 可能尚未真正收到
HTTP 请求，但控制面一旦在边界之后失联，就不能证明副作用没有发生，因此恢复时必须按幂等性裁决为
重放或 `UNKNOWN`。Worker 当前未回传更细的“已接收”持久化确认；这是明确的 Infinity 工程适配边界，
不能把该状态解释成 Codex 或容器已经实际启动命令。

瞬时 delta 不进入 Transcript，也不能触发工具执行；观察器发生异常时 Runtime 只记录安全事件并
继续消费供应商流，不把 UI 或诊断故障误判为模型调用失败。采样必须收到一个明确的正常或非正常
终态；terminal 前物理 EOF、完成项序号冲突、重复终态以及停止原因与工具调用不一致都会失败关闭。

Codex 的 Responses 路径会在 `OutputItemDone` 到达时记录完成项，并可立即建立工具 Future；
`response.completed` 只结束本次 sampling，之后仍会等待工具结果并判断是否继续同一 Turn。
Infinity 当前虽然在 SPI 中保留 `ModelOutputItemCompleted`，但 `ModelInvocationRuntime` 会先缓存
完成项，直到收到明确 terminal 才把一个 `ModelStep` 交给 `RegularSessionTask`；后者再原子持久化
`ModelOutputBatch` 并派发工具。这是为多供应商统一语义和 MySQL 崩溃恢复采用的
**Infinity 工程适配**，不声称具有 Codex 在采样尚未结束时启动工具的相同延迟特性。

最终模型输出先把有序输出批次与 Step=`FINAL_READY` 原子提交。`RegularSessionTask` 只把
最终 Step 标识和已持久化文本交还 Harness，不单独完成 Step。Harness 随后调用
`finalizeFinalResponse`：存储层在同一 Task/Thread 锁与事务中完成 Step、推进
`lastCompletedStep`，再检查晚到 Steer。没有 pending input 时同步完成 Task/Turn/Thread；
存在 pending input 时也提交 Step 进度，但保持聚合为 `RUNNING` 并继续下一次采样。

如果进程在原子收口前退出，恢复器直接重建 `FINAL_READY` 文本并再次进入同一收口事务，
不会调用模型；事务提交后退出则不存在“Step 已完成但 Turn 未裁决”的半完成事实。
`FINAL_READY` 是 Infinity 跨进程恢复检查点，对应 Codex 已完成 sampling、尚未结束 Turn
收口的窗口，不声称 Codex 存在同名状态。

当模型流返回 `ModelResponseTerminated(MAX_OUTPUT/FAILED)` 时，该次响应不是可继续执行的正常采样。
`RegularSessionTask` 只收集已完成文本与可回放 Provider State，并忽略该响应中全部 Tool Call；
`AgentHarness` 随后以 `finalizeModelResponseFailure` 在同一原子边界内追加安全完成项、把
Step/Task/Turn/Thread 终结为 `FAILED` 并释放 Active Turn。该分支不进入
`ModelInvocationRuntime` 重试，因此崩溃恢复也不会重新采样。MySQL 聚合事务是明确的
**Infinity 工程适配**；它保留 Codex“已完成 Output Item 是事实，只有
`response.completed` 构成正常采样终点”的参考语义。

### 4.3 中断

```text
原子提交 Task=INTERRUPTING + TASK_CANCELLATION_REQUESTED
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

中断请求通过 `AgentStateStore.requestTaskInterruption` 提交。该命令携带当前 task attempt
作为 fencing token；状态迁移与取消请求 Item 要么同时可见，要么同时回滚。相同 attempt
的并发或重复请求只允许第一次返回 `REQUESTED` 并追加一条审计事实，后续返回
`ALREADY_REQUESTED`；旧 attempt、终态任务或失去状态竞争时返回 `LOST_RACE`。Scheduler、
Submission Loop、Lease 丢失处理和 Harness 收口都必须经过该入口，不能各自拼接状态 CAS
与 Item 追加。

Codex 可验证的参考语义是：取消令牌只接受一次取消，Session 等待协作式退出后按需强制
终止，并最终只发布一个 Turn 中断终态。`INTERRUPTING`、task attempt、MySQL 行锁以及
`TASK_CANCELLATION_REQUESTED` 是为多 JVM 持久化该顺序增加的 **Infinity 工程适配**，
不声明 Codex 使用同名数据库状态或审计事件。

阻塞中的模型流不能只依赖下一次轮询观察取消。`CancellationTokenSource` 支持注册一次性取消
回调；模型协议适配器用该回调关闭底层 HTTP/SSE Stream，使当前阻塞读取退出。注册句柄离开
作用域时撤销尚未触发的回调，取消已经发生时则立即执行。单个资源关闭失败不得阻止其他取消
回调，也不得把供应商异常正文写入日志。

中断标记使用 `TranscriptEntryType.CONTEXT` 持久化，并以
`<turn_aborted>...</turn_aborted>` 包裹。它明确告诉下一次模型采样：用户主动中断了
上一轮，正在运行的工具或命令可能仍在后台继续或只完成部分操作，必须重新检查真实状态。

### 4.4 崩溃恢复

```text
扫描过期 Lease
    ↓
CAS 抢占恢复权并增加 attempt
    ↓
同一原子边界迁移 Task/Step/Tool、推进 Turn/Thread 并追加 RECOVERY_STARTED
    ↓
遗留 RUNNING Tool → UNKNOWN
    ↓
存在非幂等 UNKNOWN？
    ├── 是：RECONCILIATION_REQUIRED
    └── 否：CAS：当前 attempt 的 RECOVERING → QUEUED
              ├── 成功：逐调用安全重放
              └── 失败：释放恢复 Lease，不把并发中断或终结后的任务重新提交
```

恢复后新采样序号使用历史 `max(step.sequence) + 1`，而不是只看
`lastCompletedStep + 1`。崩溃留下的 `ABORTED` Step 仍然占用一次采样预算，避免在新
attempt 中重复使用旧序号，也使最大步骤限制对失败和恢复保持一致。

`AgentStateStore` 不暴露“先改 Task、再改 Turn、最后补 Item”一类无 fencing 的兼容
写入口。Runtime 只能提交 `requestTaskInterruption`、`beginTaskRecovery`、
`prepareModelStep`、`persistModelOutputBatch`、`finalizeFinalResponse`、
`finalizeModelResponseFailure` 和 `finalizeTask`
等聚合命令；内存实现与 MySQL 实现必须提供
相同的可观察边界。这样确定性测试不会因为绕过生产事务而掩盖半完成恢复状态。

### 4.5 调度器清理失败语义

> **Infinity 工程适配：** 以下 Lease、到期恢复和 completion 收口用于 Java 多线程与
> MySQL 多实例部署，不描述成 Codex 的原生持久化实现。它保留的 Codex 参考语义是：
> 中断先关闭执行边界、任务终态只收口一次，后台执行的晚到结果不能反转已确定事实。

```text
Task 已由 Harness 写入业务终态
    ↓
Scheduler 尝试释放持久化 Lease
    ├── 成功：正常移除本地映射与容量槽位
    └── 失败：记录安全结构化事件，保留 Lease 等待 expires_at 到期
                    ↓
              仍然移除本地映射、释放容量并完成 completion
```

Lease 只表达执行所有权，不是 Task、Turn 或 Thread 的业务终态。因而
`releaseTaskLease` 失败不能把已经完成的任务改写成失败，也不能阻止 JVM 内资源回收。
准入回滚时使用相同原则：即使 Lease 释放失败，任务句柄也以原准入异常完成，本地活动
映射和准入槽位仍必须释放。

强制中断先请求 Harness 关闭工具派发边界并持久化中断事实；如果该事务失败，Scheduler
仍会取消执行 Future、清理本地资源，并通过 completion 暴露终态事务异常。后续是否恢复
由持久化 Task 状态、attempt fencing 与 Lease 到期共同裁决，不在调度器内猜测业务终态。

相关安全日志事件：

- `infinity.agent.task.cancellation_requested`：本地 Scheduler 首次提交中断请求；
- `infinity.agent.task.remote_cancellation_requested`：非 Lease Owner 首次提交跨节点中断请求；
- `infinity.agent.task.admission_lease_release_failed`：准入回滚时 Lease 释放失败；
- `infinity.agent.task.admission_finalization_failed`：准入拒绝后的持久化补偿失败，原始提交仍会收到失败；
- `infinity.agent.task.completion_lease_release_failed`：任务完成清理时 Lease 释放失败；
- `infinity.agent.task.abort_finalization_failed`：Harness 未能持久化强制中断终态。
- `infinity.agent.recovery.final_ready_resumed`：恢复器重建已持久化最终文本并交还原子收口，未重新调用模型，也未提前完成 Step。
- `infinity.agent.final_response.input_pending`：FINAL_READY Step 已原子完成，但事务发现晚到 Steer，Task 保持运行并继续采样。
- `infinity.agent.final_response.lost_race`：最终响应收口失去 task attempt 或状态裁决权，只重读持久化赢家。
- `infinity.agent.model.response_terminated`：采样以 `MAX_OUTPUT/FAILED` 终止，只记录错误码与各类项目数量。
- `infinity.agent.model.response_failure_finalized`：安全完成项与失败聚合已在同一存储边界内收口。
- `infinity.agent.model.stream_observer_failed`：增量观察器失败但采样继续；只记录事件类型、模型重试 attempt 和异常类型，不记录 delta 或响应正文。
- `infinity.agent.model.stream_close_failed`：SDK 流资源关闭失败；只记录协议和异常类型，不覆盖 sampling 主裁决。
- `infinity.agent.recovery.model_incompatible`：当前节点模型快照不兼容，恢复器在抢占 Lease 前跳过任务；只记录 attempt 与稳定漂移分类。
- `infinity.agent.turn.error_listener_failed`：Task/Turn 错误终态已经提交，但可选生命周期扩展失败；只记录错误分类和异常类型。

## 5. 类说明

### api

| 类 | 职责 |
|---|---|
| `AgentRuntime` | 创建 Thread/Turn/Task，管理 Thread 级 Submission Loop，并提供提交、中断和恢复入口。 |
| `RunTurnCommand` | 显式 START 命令；区分真实用户输入与 Runtime 内部 continuation 上下文。 |
| `SteerTurnCommand` | 显式 STEER 命令；用 `expectedTurnId` 和稳定 messageId 绑定目标活动 Turn。 |
| `RunTurnResult` | 任务完成、失败、中断或对账后的稳定返回对象。 |

### cancellation

| 类 | 职责 |
|---|---|
| `CancellationTokenSource` | 同时承担取消触发者和 `CancellationSignal` 观察者，保存稳定中断原因，并以一次性回调主动关闭阻塞资源。 |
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
| `ActiveTurnExistsException` | 普通 START 观察到活动 Turn 时失败关闭，并返回当前 Turn 标识供调用方显式决定是否 Steer。 |
| `SteerTargetMismatchException` | expectedTurnId 与当前活动 Turn 不一致或已无活动 Turn，拒绝晚到 Steer。 |
| `ApprovalRequiredException` | 工具批次尚未派发但需要人工决定，Harness 将 Task 持久化为 `WAITING_APPROVAL`。 |
| `MaximumStepsExceededException` | Agent 超出步骤预算。 |
| `ModelResponseTerminatedException` | 表示供应商响应以 MAX_OUTPUT 或 FAILED 非正常结束，并携带已完成输出交给 Harness 原子收口。 |
| `AgentThreadNotFoundException` | Runtime 命令引用不存在的 Thread；由不同宿主映射为各自协议错误。 |
| `ModelConfigurationDriftException` | 当前节点模型配置与 Turn 冻结快照不兼容，稳定返回 `MODEL_CONFIGURATION_DRIFT`。 |
| `ModelConfigurationDriftKind` | 区分模型删除、协议、四个能力位、Profile、Route 与任务配置漂移。 |
| `ReconciliationRequiredException` | 外部副作用无法确认，需要人工对账。 |
| `TaskLeaseUnavailableException` | 当前节点未获得任务独占 Lease。 |
| `UserInputRejectedException` | 在 Submission mutation 前以稳定错误码拒绝纯空白或超过 Codex 字符上限的输入。 |

### harness

| 类 | 职责 |
|---|---|
| `AgentHarness` | 统一任务启动、成功、失败、中断和对账终态，并以 CAS 解决并发终态竞争。 |
| `SessionTask` | 可扩展工作流接口，对应普通执行、审查、压缩等任务类型。 |
| `RegularSessionTask` | 按“采样请求、响应分类、批次持久化、工具执行、最终收口”阶段实现模型—工具—观察循环，并处理 fresh input/Steer 顺序、未完成 Step 与 FINAL_READY 恢复。 |
| `SessionTaskResult` | SessionTask 正常退出时交给 Harness 的 FINAL_READY Step 标识和已持久化最终文本。 |
| `TaskExecutionContext` | 向 SessionTask 提供存储、步骤工厂、模型运行时、工具运行时和时钟。 |
| `TurnErrorListener` | 对应 Codex Turn Error 生命周期扩展；只在错误终态持久化后接收安全分类，不能反转 Task/Turn 终态。 |
| `TurnErrorKind` | 区分明确硬使用额度与其他不可重试或重试耗尽的终止性 Turn 错误。 |

### goal

| 类 | 职责 |
|---|---|
| `GoalUsageTracker` | 在模型 sampling 完成后接收 Step、Token 用量和耗时；无 Goal 时为空实现。 |

### compaction

| 类 | 职责 |
|---|---|
| `ContextCompactionRuntime` | 在 Step 安全点触发压缩；无配置时使用明确的空实现。 |
| `DefaultContextCompactionRuntime` | 从 Store 构建压缩上下文，调用 `agent-compaction` 并记录不含正文的安全事件。 |

### model

| 类 | 职责 |
|---|---|
| `ModelInvocationRuntime` | 打开并拉取 `ModelResponseStream`，隔离瞬时观察事件，按序聚合权威完成项，校验明确终态，并统一执行可重试异常分类与指数退避。 |
| `TranscriptMapper` | 把持久化 Transcript 重建为 Provider 无关消息。 |
| `TurnModelSnapshotResolver` | 创建包含可信基础指令但不含 Provider 凭证的 Task 模型快照；恢复或采样前验证当前节点兼容，并从持久化快照重建 `ModelInfo`。 |

### scheduler

| 类 | 职责 |
|---|---|
| `AgentTaskScheduler` | 有界准入、全局并发限制、任务 Lease、心跳、跨节点中断，以及不依赖 Lease 释放成功的本地资源收口。 |
| `TaskHandle` | 统一表示本地可等待任务和远端分离任务。 |
| `ActiveTaskHandle` | 描述 Thread 当前活动 Task、Turn 和句柄。 |
| `TaskCompletionListener` | Task 成功释放调度资源后通知 Thread Idle 扩展；阶段七 Goal continuation 使用该安全点。 |

### submission

| 类 | 职责 |
|---|---|
| `SessionSubmissionLoop` | 使用单线程队列串行化一个 Thread 的 START、STEER 和 INTERRUPT；仅在消息边界完成决策 Future。 |
| `SubmissionDisposition` | 表示输入启动了新任务还是被注入为 Steer。 |
| `SubmissionReceipt` | 返回 submission、Thread、Turn、Task 和任务句柄。 |

### step

| 类 | 职责 |
|---|---|
| `StepContextFactory` | 捕获或恢复单次模型采样的固定环境和工具目录。 |
| `StepContextSnapshot` | 保存 Turn、世界状态、工具目录、步骤号和综合指纹。 |
| `TurnContextSnapshot` | 固定模型、预算、并行策略、任务 attempt 和 Thread 的逻辑 `WorkspaceRef`；不保存动态内容修订。 |
| `TurnConfigurationFingerprint` | 使用持久化模型快照、工作区、预算与本地工具策略计算稳定 Turn 指纹。 |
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
| `ToolAuthorizationRuntime` | 在整个批次提交 Future 前完成参数级 Policy、Approval 恢复或模型可见拒绝。 |
| `ToolExecutionGate` | 使用公平读写锁实现并行安全工具共享执行、排他工具全局屏障。 |
| `ToolRegistry` | 合并内置和外部工具来源，保存完整执行目录，并按 DIRECT/DEFERRED/HIDDEN 生成模型目录快照。 |
| `ToolBatchResult` | 保存按模型调用顺序排列的工具结果。 |
| `ToolActivationStore` | 持久化 Thread 级延迟工具激活，并保留首次激活来源 Step。 |
| `InMemoryToolActivationStore` | 单进程测试使用的并发安全激活存储。 |
| `ToolCatalogState` | 保存节点当前完整执行器目录并进行稳定文本相关性检索。 |
| `ToolSearchCodec` | 隔离 `tool_search` 参数和结果 JSON 协议。 |
| `ToolSearchQuery` | 保存已校验的工具检索文本与结果上限。 |
| `ToolSearchTool` | 搜索 DEFERRED 工具并使命中定义从下一 Step 起可见。 |

### recovery、store 与 support

| 类 | 职责 |
|---|---|
| `TaskRecoveryCoordinator` | 扫描失效 Lease，根据工具幂等性选择重放、中断补偿或人工对账。 |
| `AgentStateStore` | 定义 Thread、Active Turn、Task attempt、Step、Transcript、Item、Tool Ledger、Lease 和持久化收件箱端口；跨聚合行为只暴露带 attempt fencing 的原子命令。 |
| `InMemoryAgentStateStore` | 线程安全的内存实现，用于单元测试和确定性场景验收。 |
| `ActiveTaskCreation` | 原子创建唯一活动 Turn、Task 与初始生命周期 Item 的命令；首条 Context/Initial Input Transcript 由真实模型 Step 写入。 |
| `ActiveTaskConflictException` | 显式表达 Active Turn 槽位已被并发 START 占用；Runtime 把它映射为 ActiveTurnExists，不自动 Steer。 |
| `TranscriptWrite` | 在聚合命令中承载一条待追加的模型可见历史，关联标识和 attempt 由外层事务统一提供。 |
| `ItemWrite` | 在聚合命令中承载一条待追加的生命周期事件，避免调用方混入其他 Task 数据。 |
| `ModelStepPreparation` | 在模型请求前原子提交 Step、不可变世界状态，以及按 `CONTEXT → USER/INTERNAL_CONTEXT` 排序的模型历史。 |
| `ModelOutputBatch` | 在工具派发前原子提交一次已经收到明确 terminal 的有序模型输出命令；该批次化是 Infinity 的恢复适配。 |
| `ToolObservationBatch` | 在同一存储边界中按模型调用顺序提交整批工具结果并完成对应 Step。 |
| `ModelResponseFailureFinalization` | 在同一事务中持久化非正常模型响应的已完成输出、关闭 Step 并终结 Task/Turn/Thread。 |
| `FinalResponseFinalization` | 在同一事务中完成 FINAL_READY Step、推进任务进度并裁决成功终态或继续晚到 Steer。 |
| `TaskFinalization` | 原子收口 Task、Turn、Thread、终态历史并释放 Active Turn 槽位的命令。 |
| `TaskFinalizationOutcome` | 区分终结成功、attempt/状态竞争失败，以及存在晚到 Steer 需继续同一 Task。 |
| `TaskInterruptionRequest` | 携带 task attempt 与安全取消 Item，原子请求任务进入 INTERRUPTING。 |
| `TaskInterruptionOutcome` | 区分首次中断请求、同 attempt 幂等重复请求和失去裁决权。 |
| `Hashing` | 提供稳定 SHA-256 指纹。 |
| `Sleeper` | 抽象模型重试等待，便于测试替换。 |

## 6. 核心不变量

- `AgentStateStore` 提供有界的 Thread、Turn 和最近 Item 读取端口，供 App Server 重建
  客户端视图。这些端口只读取已提交事实，不参与 Submission、Scheduler 或 Harness 状态迁移，
  也不能被客户端用来直接修改 Runtime 聚合。

1. 一个 Thread 同时只有一个活动 Task。
2. Task 创建不得预捕获世界状态；每个真实采样 Step 只捕获一份工具目录和世界状态快照，并在模型请求前持久化。
3. 工具执行前必须先持久化 `PLANNED`，派发时 CAS 为 `RUNNING`。
4. 并行工具可以乱序完成，但结果必须按模型调用顺序回填。
5. `RUNNING` 工具失去结果后只能变为 `UNKNOWN`。
6. 非幂等 `UNKNOWN` 不得自动恢复。
7. 任务终态由持久化 CAS 裁决，进程内锁不能替代数据库原子更新。
8. 中断请求的 `INTERRUPTING` 状态与 `TASK_CANCELLATION_REQUESTED` Item 必须原子提交；
   相同 task attempt 的并发或重复请求只能形成一条审计事实，并优先于晚到的成功或失败结果。
9. Active Turn 槽位、任务创建与初始生命周期 Item 必须在同一持久化事务中提交；首条模型历史只允许由 `prepareModelStep` 按 `CONTEXT → USER/INTERNAL_CONTEXT` 顺序写入。
10. Task attempt 是所有异步写入的 fencing token；旧 attempt 的晚到结果必须被拒绝。
    模型供应商重试使用独立的 model attempt，不得改变或替代 Task attempt。
11. 世界状态快照只允许首次写入或相同内容幂等重放，不允许覆盖既有 Step 事实。
12. 任务完成前必须再次检查持久化收件箱；存在未应用 Steer 时继续同一 Task，而不是释放 Active Turn。
13. Lease 释放失败不得覆盖已持久化业务终态，也不得泄漏本地活动映射、容量槽位或 completion。
14. Harness 强制中断失败时仍必须取消执行 Future；错误通过 completion 暴露并等待持久化恢复裁决。
15. Turn 创建时把 `ModelInfo` 转成包含可信基础指令但不含 Provider 凭证的 `TaskModelSnapshot` 并随 Task 持久化；恢复节点在认领 Lease 前校验协议、基础指令、四个能力位、Profile 与 Route，采样时从持久化快照重建 `ModelInfo`。基础指令变化稳定分类为 `BASE_INSTRUCTIONS_CHANGED`，API Key 轮换不构成漂移。
16. `ModelProviderStateOutput` 按模型原始输出顺序追加为 `PROVIDER_STATE` Transcript，`TranscriptMapper` 只重建带完整归属元数据的 `ProviderStateMessage`。
17. 跨 JVM START 竞争只有一个任务可以占用 Active Turn 槽位；失败方返回明确 ActiveTurnExists，
    只有调用方随后发出的 expectedTurnId Steer 才允许条件入队，其他持久化异常必须失败。
18. 模型 delta 只用于观察，不能直接写入 Transcript、创建 Tool Ledger 或触发工具 Handler；只有协议确认完成的输出项才可进入最终批次。
19. 一次采样必须收到唯一明确 terminal；terminal 前 EOF 不得被当作成功，非正常 terminal 中的工具调用不得执行。
20. 观察器异常与模型传输异常彼此隔离；观察器失败不得消耗模型重试预算，日志不得包含增量正文。
21. 自动压缩只允许发生在没有半完成工具批次的 Step 安全点；压缩安装失败时原始可见历史保持不变。
22. `tool_search` 只激活 DEFERRED 工具且从下一 Step 生效；恢复未完成搜索 Step 时必须排除
    由该 Step 自身产生的激活记录，避免把正常目录变化误判为漂移。
23. HIDDEN 工具不能通过搜索暴露；MCP、Skill 和 Context Source 适配器仍必须进入统一
    Policy、Approval、并行栅栏、账本、超时和取消边界。

Codex 在内存 TurnContext 中直接持有 `ModelInfo` 与 Model Provider，并把 base instructions 作为
请求顶层指令和 Session 恢复事实。Infinity 为 Java/MySQL 跨进程恢复持久化包含基础指令但无 Provider
凭证的 Task 模型快照，并在当前节点兼容后使用现有 Provider 客户端执行；
这是明确的 Infinity 工程适配，不声称 Codex 使用同一数据库结构。

基础指令正文不会写入 Runtime 结构化日志。`TaskModelSnapshot`、`ModelInfo` 和 `ModelRequest`
均覆盖安全摘要；Turn 配置指纹只使用基础指令 SHA-256，不把正文放入中间字符串。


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

## 8. 阶段七 Goal 生命周期扩展

Runtime 不依赖 `agent-goal`，只暴露两个窄扩展点：

- `GoalUsageTracker` 在一次完整 sampling 后接收 Step fence、Token 用量和耗时；
- `TurnErrorListener` 在 Task/Turn 错误终态提交后接收 `USAGE_LIMIT_EXCEEDED` 或
  `TURN_ERROR`。

Control Plane 的 Goal 适配器根据持久化 Step 中的 goalId 更新目标。明确的硬额度错误停止为
`USAGE_LIMITED`；普通 429 仍先重试，重试耗尽或其他终止错误停止为 `BLOCKED`。用户中断、审批
等待和人工对账不是 Turn Error，不通过该 Hook 猜测 Goal 状态。生命周期监听器失败不能回滚已提交
Task/Turn 终态，只记录安全日志。

Goal continuation 通过 `TaskCompletionListener` 在调度器已经释放 Lease、本地活动映射和并发槽位后
触发，并重新进入正常 START/Submission/Harness 路径。它不是在 SessionTask 内递归调用模型，也不
绕过 Active Turn 条件写。

## 9. 构建与测试

测试类路径使用 Logback 作为 SLF4J 后端，确保调度、中断和恢复场景实际经过与生产控制面相同的日志门面；测试配置仍不得输出 Prompt、工具参数或工具原始结果。

Runtime 生产代码只依赖 `model-spi`；确定性 `model-fake` 仅以 test scope 进入测试类路径。`RuntimeAcceptanceMain` 和 `ContextHarnessAcceptanceMain` 保留可读场景编排，由 `RuntimeHarnessAcceptanceTest` 接入 JUnit/Surefire，任一失败都会使 Maven Reactor 失败。`AgentTaskSchedulerReliabilityTest` 使用真实 Harness、SessionTask 与内存存储，只在存储端口边界注入故障，覆盖完成后 Lease 释放失败、准入回滚清理失败、协作式取消终结失败和强制中断终结失败。

完整模块测试：

```bash
./mvnw -B -ntp -pl agent-runtime -am test
```

单独执行 Runtime 或 Context Harness 场景：

```bash
bash scripts/runtime-acceptance.sh
bash scripts/context-harness-acceptance.sh
```

手工运行 `main()` 只用于诊断输出，不构成正式验收结论。
