# Codex Runtime 对齐分析与 Infinity Agent 映射

> 阶段 11 的 Subagent、ReviewTask 与根树控制语义见
> [`S11-CODEX-SUBAGENT-MAPPING.md`](S11-CODEX-SUBAGENT-MAPPING.md)；阶段 12 的生产治理
> 边界见 [`S12-PRODUCTION-GOVERNANCE-MAPPING.md`](S12-PRODUCTION-GOVERNANCE-MAPPING.md)。
> 阶段 1—12 的整体复杂度和偏差审计见
> [`ARCHITECTURE-AUDIT-S12.md`](ARCHITECTURE-AUDIT-S12.md)。

## 说明

本文以 OpenAI Codex 公开仓库的 Runtime 代码为设计参考。目标是复刻其可观察的工程语义，而不是逐行翻译 Rust 实现，也不声称覆盖 Codex 闭源云控制面。

早期 Runtime 分析基线为 OpenAI `codex` 仓库提交
`5c0e582c59892dbec89af78ae62c784d3da6c9cb`；阶段 11—12 复核基线更新为
`21db216db05d13713f09189fc44872d22cf47fc4`。主要证据来自下列公开路径：

```text
codex-rs/protocol/src/protocol.rs
codex-rs/core/src/session/
codex-rs/core/src/tasks/
codex-rs/core/src/tools/parallel.rs
codex-rs/core/src/context_manager/
codex-rs/core/src/context/turn_aborted.rs
codex-rs/core/src/context/world_state/
codex-rs/core/src/agents_md.rs
codex-rs/core/src/client.rs
```

这里记录的是公开代码能够证明的行为。MySQL 事务、跨 JVM Lease、持久化 Inbox 和
Java 虚拟线程均属于 Infinity 工程适配，不作为 Codex 原生实现描述。

## 1. Submission Loop

Codex 把 User Input、Interrupt、Approval、Compact、Rollback、Shell Command 等统一表示为 Submission/Op，并由 Session Submission Loop 顺序分发。它不是让每个 HTTP 请求直接进入 Agent Loop。

Infinity Agent 对应：

```text
SessionSubmissionLoop
SubmissionReceipt
SubmissionDisposition
```

Infinity 的 `SessionSubmissionLoop` 使用单线程虚拟线程和有界队列，这是 Java 宿主对 Codex
Session 顺序分发语义的工程适配。队列消息的 `CompletableFuture` 只表示 START/STEER/INTERRUPT
决策已经完成，不表示 Agent Task 已执行完成；业务分支返回普通结果，只有消息处理边界负责
完成 Future，避免把异步回调传播到任务创建、Steer 条件写和补偿事务内部。

当前阶段实现 START、STEER 和 INTERRUPT；Approval、Compact、Rollback 后续补齐。

## 2. SessionTask 与 Task Harness

Codex 用小型 `SessionTask` 接口抽象 Regular、Review、Compact 等任务，并为每个任务绑定：

```text
TurnContext
CancellationToken
Task Handle
Task Kind
Tracing Span
Abort Hook
```

Infinity Agent 对应：

```text
SessionTask
RegularSessionTask
AgentHarness
AgentTaskScheduler
TaskExecutionContext
```

`AgentHarness` 是 Infinity Agent 对这些分散职责的统一命名，不表示 Codex 生产代码存在同名单类。

## 3. Turn Sampling Loop

Codex 的 Regular Task 在一个 Turn 中循环 Sampling：

```text
构建 Step Context
→ 构建模型输入和工具快照
→ 模型流式输出
→ 启动工具 Future
→ 收集 Tool Result
→ 判断 needs_follow_up
→ 下一次 Sampling
```

Infinity Agent 对应：

```text
RegularSessionTask
StepContextFactory
ModelInvocationRuntime
ToolCallRuntime
TranscriptMapper
```

`RegularSessionTask` 的主循环按公开语义划分为：构建持久化输入、模型采样、输出分类、
完整批次持久化、工具执行与最终响应收口。辅助方法只对应这些真实阶段，不为单次调用的
普通赋值创建额外抽象；`CollectedModelOutput` 只是同一次 sampling response 的阶段数据，
不作为新的领域概念或 Codex 类型映射。

S4.2 已把同步与真实供应商流统一为 `ModelResponseStream` 拉取契约：delta 只进入观察器，
`ModelOutputItemCompleted` 表示权威完整项，明确 terminal 才结束 sampling，terminal 前 EOF
按传输失败处理。Codex 可在 `OutputItemDone` 时记录 Item 并启动工具 Future；Infinity 当前
仍缓存完成项，待 terminal 后原子写入 `ModelOutputBatch` 再派发工具。这是为 Chat 兼容协议、
MySQL 事务和跨进程恢复保留的 **Infinity 工程适配**。详细证据与差异见
`S4-2-CODEX-STREAMING-MAPPING.md`。

## 4. Step Context Snapshot 与漂移

Codex 在每个 Sampling Request 前捕获精确的环境、MCP、AGENTS.md 和工具视图，确保“模型看到的工具”和“随后实际执行的工具”属于同一请求快照；同时维护 World State 基线与增量。

Infinity Agent 当前将以下内容做成 Fingerprint：

```text
Turn Context
Workspace Revision
World State
Tool Catalog
```

写操作执行前重新检查 Workspace Revision；恢复未完成 Step 时检查 Tool Catalog Fingerprint，避免使用变化后的实现重放旧调用。

## 5. Tool 并行 Harness

Codex 使用读写锁语义：

```text
supports_parallel=true  → read lock
supports_parallel=false → write lock
```

因此多个并行安全 Tool 可以重叠，排他 Tool 会等待所有读 Tool 完成并阻塞后续调用。Tool Future 使用有序集合收集，使结果按模型原始顺序写回。

Infinity Agent 对应：

```text
ToolExecutionGate
ToolCallRuntime
ToolParallelism.PARALLEL_SAFE
ToolParallelism.EXCLUSIVE
```

Tool 的 Handler Timeout 从真正获得执行许可后开始，不把 Gate 等待时间算入 Handler 超时。

## 6. Tool 错误边界

Codex 区分：

```text
可作为 Tool Output 返回模型的普通错误
必须终止 Turn 的 Fatal 错误
用户中断产生的 Aborted Tool Output
```

Infinity Agent 对应：

```text
ToolExecutionException + ToolFailureKind
FatalToolExecutionException
ToolExecutionStatus.ABORTED / UNKNOWN
```

Malformed Arguments 作为失败 Tool Result 返回模型，而不是在 JSON 解析层直接终止整个任务。

## 7. 中断

Codex 的中断路径先取消 CancellationToken，短暂等待任务自行退出，随后强制 Abort，并在历史中写入模型可见的 Turn Interrupted 标记，再发送终态事件。

Infinity Agent 对应：

```text
TaskAbortReason
CancellationTokenSource
AgentTaskScheduler.interrupt
AgentHarness.forceAbort
TranscriptEntryType.CONTEXT 中的 <turn_aborted> 片段
```

跨 JVM 中断通过 MySQL Task 状态传播，Lease Owner 在 Heartbeat 中观察 `INTERRUPTING`。

## 8. 持久化与恢复

Codex 将 Rollout Item 追加写入持久化日志，Resume 时通过 Replay 重建历史、设置、World State 和 Compaction Window，而不是只反序列化一个可变 Session 对象。

Infinity Agent 当前采用：

```text
agent_item / agent_transcript 追加记录
agent_task / agent_step / agent_tool_execution 状态索引
TaskRecoveryCoordinator
```

本阶段重点解决 Tool Dispatch Boundary：

```text
PLANNED → 尚未执行，可安全终止为 ABORTED
RUNNING → 已跨过执行边界，进程丢失后只能标记 UNKNOWN
```

非幂等 UNKNOWN 不自动重试。

## 9. Pending Input / Steer

Codex 将运行期间的新用户输入放入 Turn-local Pending Input；当 Sampling 到达安全点后合并到历史，必要时继续同一 Turn。多 Agent Mailbox 还区分当前 Turn 与下一 Turn 的投递阶段。

Infinity Agent 当前实现：

```text
agent_input_queue
SessionSubmissionLoop 的 STEER
RegularSessionTask 的 Step 安全点 drain
```

当前阶段只对齐单 Session 的 pending input 安全点；多 Agent mailbox 不属于本阶段能力，
文档不预先承诺其数据模型。

## 10. 重试与异常

Codex 只对可重试的模型流错误重试，并带退避；重试耗尽时可从 WebSocket 降级到 HTTPS。普通 Turn 错误被事件化，使用户后续仍可继续会话。

Infinity Agent 当前实现：

```text
ModelErrorKind
ModelInvocationRuntime
指数退避参数
错误类型到 Task/Turn 终态映射
```

传输降级属于真实模型 Adapter 阶段。

## 当前差距

阶段 2 尚未覆盖 Codex 的：

- Responses/WebSocket 传输与流事件处理；
- Approval 和 Request User Input Waiter；
- Context Compaction 与 Rollout Replay 全语义；
- Plan/Review/Compact Task；
- MCP、Skills、Hooks；
- Terminal Process Manager；
- Docker/OS Sandbox；
- Parent/Child Agent Mailbox；
- Turn Diff Tracker；
- 云端调度与容器恢复。

这些差距已经映射到后续路线图，不会通过单个“大而全”的 Agent Loop 一次性补齐。
