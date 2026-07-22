# Infinity Agent 实施路线图

## 总体原则

1. 每个阶段都对应可观察的 Codex Runtime 设计，并提供自动化验收。
2. Agent Runtime 不依赖任何模型厂商 SDK 类型。
3. MySQL 是跨 JVM 事实来源；内存对象只负责活跃执行。
4. 模型 Tool Call 必须经过 Harness、Policy、执行边界和持久化账本。
5. 所有代码执行最终进入独立 Sandbox Worker。
6. 先证明确定性 Runtime 语义，再引入真实模型的不确定性。
7. Infinity Agent 的目标是通用 Agent Runtime；软件工程和代码仓库是第一个执行域，不是架构边界。
8. 公开资料不能证明的 Codex 行为必须标记为未知；Java、MySQL 和跨进程差异必须标记为 **Infinity 工程适配**。

## 阶段 1：工程基线与确定性闭环

### 目标

建立 Maven 多模块、领域模型、Model/Tool SPI、Fake Model、MySQL 和 REST 骨架。

### 主要验收

- Thread 可多轮运行；
- Fake Model 完成 Model → Echo Tool → Model；
- Item 顺序和状态迁移正确；
- Flyway V1 可创建基础表；
- Runtime 不依赖 Spring 或厂商 SDK。

## 阶段 2：Agent Runtime 与 Harness（实现基线已形成）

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

### 验收目标

- `./scripts/verify-phase2.sh` 应通过；
- Runtime JUnit 与 30 个 Harness 场景覆盖目标包含 `MAX_OUTPUT/FAILED` 非正常模型响应的原子失败收口；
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

### 阶段三交付时的明确边界

阶段三完成同步双协议与供应商状态回放时，尚未实现 Responses/Chat 的流式文本和
Tool Arguments 增量重组；该历史边界由阶段 4.2 扩展，不能反向描述成阶段三已完成。

## 阶段 4：Context Harness 与只读代码仓库（首个执行域基线）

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

## 阶段 4.2：真实流式模型协议（当前工作分支，代码完成待验收）

### Codex 对齐目标

```text
Model Streaming
Typed Response Events
Incremental Tool Arguments
Cancellation
Final Response Assembly
```

### 范围

- Responses API 流式文本与 Function Call Arguments 事件；
- Chat Completions 流式文本、Tool Call 索引与 Arguments 增量；
- Provider 无关的瞬时观察事件、权威完成项和 sampling 终态；
- delta 只用于观察；完成项是权威内存事实；Infinity 当前在明确终态后原子持久化整个输出批次；
- 取消、异常结束、截断与最终响应组装；
- 本机回环 HTTP 线协议契约测试。

### Codex 语义与 Infinity 适配

Codex 在 Responses `OutputItemDone` 到达时记录完整输出项并可启动工具 Future，随后以
`response.completed` 结束 sampling，再等待已经启动的工具并判断是否继续下一次 sampling。
Infinity 的拉取式 SPI 保留了完成项与终态边界，但为了让 Responses、Chat 兼容协议与
MySQL 崩溃恢复使用同一提交规则，目前缓存完成项直到 sampling 终态，再原子写入
`ModelOutputBatch` 并派发工具。这是 **Infinity 工程适配**，后续如调整为提前派发，必须
先补齐逐 Item 持久化、终态失败补偿和跨进程恢复不变量。

### 验收标准

- 两种协议的文本增量和工具参数增量均可正确重组；
- 并行 Tool Call 的增量不会串到其他 Call；
- 流式观察事件不重复追加 Transcript；
- 取消后不再发布业务增量，最终状态可由 Runtime 收口；
- 流异常不会产生可执行的半截 Tool Call；
- 同步与流式调用归一为相同的 `ModelStep` 语义。

本阶段详细映射与用例见 `S4-2-CODEX-STREAMING-MAPPING.md` 和 `S4-2-ACCEPTANCE.md`。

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

## 阶段 6：Rollout、Replay 与崩溃恢复

### Codex 对齐目标

```text
Rollout Append Log
Replay Reconstruction
Rollback
SSE Event Resume
```

### 范围

- 追加式 Rollout/Event Store；
- Replay Reconstruction；
- Context Snapshot 历史；
- Thread Rollback；
- Outbox；
- Artifact Storage；
- SSE Last-Event-ID；
- 进程强杀恢复矩阵。

### 验收标准

- 任意关键状态点强杀后可恢复；
- 非幂等工具不重复执行；
- Replay 重建的模型历史确定一致；
- SSE 重连不丢失终态事件。

## 阶段 7：Goal、Plan 与任务纠偏

### Codex 对齐目标

```text
Plan Item
Turn/Task Instructions
Steer
Progress Update
Completion Decision
```

### 范围

- 持久化 Goal、约束、用户确认事实和 Goal Revision；
- Plan Item、进度和未完成事项；
- Steer 引起的目标修订与计划失效；
- 每个安全点进行 Goal Checkpoint；
- 完成前根据当前 Goal、约束和验证事实作出终止裁决；
- 长任务漂移检测和可解释的纠偏事件。

其中，结构化 Goal、Definition of Done 和跨 JVM 持久化裁决属于 **Infinity 工程适配**；它们参考 Codex 的计划、Steer、上下文延续和完成判断语义，不描述为 Codex 已公开的同名组件。

### 验收标准

- Goal 修改、暂停、恢复和完成裁决可重放；
- Steer 后旧计划不会继续作为当前事实执行；
- 恢复后可以重建当前 Goal、约束和未完成 Plan；
- 缺少必要用户输入时进入显式等待状态，不伪装完成；
- 工具成功不等于任务完成，必须单独通过完成条件裁决。

## 阶段 8：Context Compaction

### Codex 对齐目标

```text
Local/Remote Compaction
Compaction Prompt
Replacement History
Token Budget
```

### 范围

- Token Budget 与触发阈值；
- 本地和远端压缩适配；
- 结构化保留 Goal、约束、决策、验证事实和未完成事项；
- 压缩前后 Replacement History；
- 压缩失败、重试和回退；
- 压缩后的模型上下文重建。

### 验收标准

- Compaction 后仍保留关键约束、失败尝试和未完成计划；
- 工具调用与结果配对不被破坏；
- 压缩前后的目标完成判断一致；
- 压缩失败不会损坏原始 Rollout；
- 长任务可以跨多次压缩继续执行。

## 阶段 9：长期记忆

### Codex 对齐目标

```text
Memory Extraction
Global Consolidation
Memory Summary
Read Path
Staleness Verification
```

### 范围

- 从已完成 Rollout 提取可复用记忆候选；
- 串行全局整合和去重；
- 记忆摘要、详细记忆和来源引用；
- 按任务相关性渐进读取；
- 过期、冲突和错误记忆的验证与淘汰；
- 与显式用户输入、项目指令和实时工具结果的优先级边界。

### 验收标准

- 不把单次失败输出直接提升为长期事实；
- 记忆写入和整合可恢复且不会重复应用；
- 任务无相关记忆时不污染上下文；
- 使用记忆时可以追溯来源并重新验证易变事实；
- 用户当前指令始终高于历史记忆。

## 阶段 10：Tool、Skill、MCP 与上下文扩展

### Codex 对齐目标

```text
Tool Registry
Progressive Skill Loading
MCP Tools
Web Search
Context Sources
```

### 范围

- 大规模工具目录、命名空间和能力过滤；
- Skill 元数据发现与渐进加载；
- MCP Client 与工具适配；
- Web Search、RAG 和知识源作为受控 Context Source；
- 工具选择失败的模型可见反馈；
- 工具、Skill 和外部上下文统一经过 Policy、预算与审计边界。

### 验收标准

- 模型只看到当前任务有资格使用的工具和 Skill；
- Skill 未被选择时不加载正文；
- MCP、RAG 和 Web 结果不能提升系统权限；
- 工具不可用、参数错误和协议失败能反馈给模型继续修正；
- 大规模目录下工具选择具备固定评测集。

## 阶段 11：Git Worktree、交付与多 Agent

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

## 阶段 12：生产硬化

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
