# Infinity Agent 实施路线图

## 总体原则

1. 每个阶段都对应可观察的 Codex Runtime 设计，并提供自动化验收。
2. Agent Runtime 不依赖任何模型厂商 SDK 类型。
3. MySQL 是跨 JVM 事实来源；内存对象只负责活跃执行。
4. 模型 Tool Call 必须经过 Harness、Policy、执行边界和持久化账本。
5. 所有代码执行最终进入独立 Sandbox Worker。
6. 先证明确定性 Runtime 语义，再引入真实模型的不确定性。

## 阶段 1：工程基线与确定性闭环

### 目标

建立 Maven 多模块、领域模型、Model/Tool SPI、Fake Model、MySQL 和 REST 骨架。

### 主要验收

- Thread 可多轮运行；
- Fake Model 完成 Model → Echo Tool → Model；
- Item 顺序和状态迁移正确；
- Flyway V1 可创建基础表；
- Runtime 不依赖 Spring 或厂商 SDK。

## 阶段 2：Agent Runtime 与 Harness（已完成）

### Codex 对齐目标

```text
Submission Loop
SessionTask
Turn Sampling Loop
Tool Runtime
Cancellation
Rollout/Recovery 基础
```

### 范围

- Task/Step/Transcript/ToolExecution；
- Submission、Steer、Interrupt；
- Scheduler、Lease、Heartbeat、Backpressure；
- Agent Harness；
- Step Context 与漂移检测；
- Tool 并行/排他栅栏；
- Dispatch Boundary；
- 协作式和强制中断；
- 幂等恢复与非幂等对账；
- 结构化日志和源码门禁。

### 验收标准

- `./scripts/verify-phase2.sh` 通过；
- Runtime JUnit 与 30 个 Harness 场景全部通过，其中包含 `MAX_OUTPUT/FAILED` 非正常模型响应的原子失败收口；
- 并行 Tool 重叠但结果有序；
- 强制中断只有一个持久化终态；
- 晚到 Tool 成功不能覆盖 `UNKNOWN`；
- 跨实例 Steer 和远端中断可用；
- Workspace/Tool Catalog 漂移阻止不安全执行；
- 非幂等 UNKNOWN 不自动重放。

## 阶段 3：真实模型与多协议 Adapter

### Codex 对齐目标

```text
ModelClientSession
Responses Streaming
Retry / Backoff / Transport Fallback
Provider Metadata
```

### 范围

- `OpenAiResponsesModelGateway`；
- `OpenAiChatCompletionsModelGateway`；
- OpenAI、DeepSeek、GLM、Kimi、vLLM 配置；
- 厂商扩展字段 Round-trip；
- Provider Capability；
- 429/5xx/Timeout/Cancel 分类；
- 本机回环 HTTP 线协议契约测试。

### 验收标准

- 两种协议都能完成多轮 Tool Loop；
- Runtime 无 OpenAI SDK 类型；
- Tool Call ID 与结果映射准确；
- API Key 不进入日志或数据库；
- 可重试模型错误按退避策略执行；
- 不支持 `/responses` 的服务不会被错误路由。

### 当前明确边界

阶段三已经完成同步双协议与供应商状态回放，但尚未实现 Responses/Chat 的流式文本和
Tool Arguments 增量重组。该能力只能在后续协议增强阶段基于两种真实线协议分别实现，
不能通过普通文本回调或测试桩冒充为已完成。

## 阶段 4：Context Harness 与只读代码仓库（当前交付）

### Codex 对齐目标

```text
TurnContext
StepContext
World State
AGENTS.md
Context Diff
Input Queue Safe Point
```

### 范围

- Workspace；
- `list_files/read_file/search_text`；
- `git_status/git_diff/git_log`；
- AGENTS.md 层级；
- Context Compiler；
- 大文件截断、二进制拒绝、引用行号；
- World State 全量与增量；
- Steer 的持久化安全点。

### 验收标准

- 能回答 fixture 仓库问题并引用文件行号；
- 路径穿越和 Symlink 逃逸被拒绝；
- 仓库 Prompt Injection 不能改变系统权限；
- Context Snapshot 可重放；
- Workspace 变化产生可解释的 Context Diff。

## 阶段 5：受控修改与 Docker Execution Harness

### Codex 对齐目标

```text
apply_patch
unified_exec
Terminal Process Manager
Approval
Sandbox Policy
Turn Diff Tracker
```

### 范围

- `apply_patch/exec_process/run_tests/run_build`；
- 独立 Worker；
- Docker Sandbox；
- CPU、内存、PID、输出和超时限制；
- Policy Engine 和 Approval；
- 进程组取消；
- Git Diff Tracker。

### 验收标准

- 修复 fixture Bug 并通过测试；
- Control Plane 不执行模型命令；
- 网络默认关闭；
- Workspace 外写入和 Host Secret 访问被阻止；
- 高风险操作必须审批；
- 中断后不残留进程；
- 最终 Turn Diff 与实际工作区一致。

## 阶段 6：完整持久化、Compaction 与恢复

### Codex 对齐目标

```text
Rollout Append Log
Replay Reconstruction
Context Compaction
Rollback
SSE Event Resume
```

### 范围

- 追加式 Rollout/Event Store；
- Context Snapshot 与 Replacement History；
- Token Budget 和 Compaction Window；
- Thread Rollback；
- Outbox；
- Artifact Storage；
- SSE Last-Event-ID；
- 进程强杀恢复矩阵。

### 验收标准

- 任意关键状态点强杀后可恢复；
- 非幂等工具不重复执行；
- Replay 重建的模型历史确定一致；
- Compaction 后仍保留关键约束；
- SSE 重连不丢失终态事件。

## 阶段 7：Git Worktree、交付与多 Agent

### Codex 对齐目标

```text
Worktree Isolation
Parent/Child Agent
Mailbox
Review Task
Commit/PR Delivery
```

### 范围

- 独立 Git Worktree；
- Parent/Child Task DAG；
- Inter-Agent Mailbox；
- Review Task；
- Commit、Push、PR；
- CI 状态；
- 子代理预算和并发限制。

### 验收标准

- 子 Agent 不共享可写目录；
- Mailbox 当前 Turn/下一 Turn 语义确定；
- 父 Agent 可拒绝子 Agent 结果；
- Commit 只包含当前任务变更；
- Push/PR 经权限策略；
- 失败子任务可独立恢复或取消。

## 阶段 8：生产硬化

### 范围

- 多租户；
- Secret Broker；
- Kubernetes Worker；
- OpenTelemetry；
- 成本与配额；
- Evals；
- 模型灰度与回滚；
- 安全审计。

### 验收标准

- 租户数据和凭证隔离；
- Token、时间、成本和并发均有硬上限；
- 模型或 Prompt 升级必须通过固定 Evals；
- 审计可还原每个 Tool 的授权和执行路径。
