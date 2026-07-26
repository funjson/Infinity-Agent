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

## 阶段 4.2：真实流式模型协议（实现基线已形成）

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

## 阶段 5：受控修改与 Docker Execution Harness（实现完成，待真实环境验收）

### Codex 对齐目标

```text
apply_patch
unified_exec
Terminal Process Manager
Approval
Sandbox Policy
Turn Diff Tracker
```

### 已实现范围

- `apply_patch` 与结构化 `exec_process`；构建和测试通过 `exec_process` 的 argv 协议执行，
  不另外发明与 Codex 无对应关系的生命周期；
- Control Plane 到独立 Worker 的 `ExecutionGateway`，Control Plane 不执行模型命令；
- Worker 侧固定参数 Docker 执行、可信 Sandbox Profile 二次校验、CPU、内存、PID、输出、
  临时目录、只读根文件系统和超时限制；
- 默认关闭网络，不继承 Host 环境变量，不挂载 Docker Socket；
- Policy、Approval 与 Sandbox 三个独立边界；审批只授权一次调用，不能提升 Sandbox；
- 工具批次在任何 Future 派发前完成授权；需要审批时 Task 持久化为
  `WAITING_APPROVAL`，决定后从原 Step 恢复；
- `PLANNED -> RUNNING -> Terminal/UNKNOWN` 派发账本和 task attempt fencing；
- `TurnDiffTracker` 只聚合 Worker 确认的精确 Patch Delta；任意无法证明的进程写入会使
  本轮差异永久失效，而不是把 `git diff HEAD` 冒充本轮变化。

独立 HTTP Worker、MySQL 审批事实和跨进程 executionId 是 **Infinity 工程适配**。Codex
公开实现的对应语义位于 Tool Orchestrator、Approval、Sandbox、Unified Exec、apply_patch
和 Turn Diff Tracker，而不是一个同名远程 Worker 微服务。

### 验收标准

- 修复 fixture Bug 并通过真实 Worker 场景测试；
- Control Plane 不执行模型命令；
- 网络默认关闭；
- Workspace 外写入和 Host Secret 访问被阻止；
- 高风险操作必须审批；
- 中断后不残留进程；
- 精确 Turn Diff 与实际已确认 Patch 一致；无法证明时明确返回 `INVALIDATED`。

本轮没有运行 Docker 场景测试，不能把实现完成描述成真实环境验收通过。详细映射与测试矩阵见
`S5-CODEX-EXECUTION-HARNESS-MAPPING.md` 和 `S5-ACCEPTANCE.md`。

## 阶段 6：Rollout、Replay 与崩溃恢复（实现完成，待真实 MySQL 验收）

### Codex 对齐目标

```text
Rollout Append Log
Replay Reconstruction
Rollback
SSE Event Resume
```

### 已实现范围

- 新 Thread 从 `SESSION_META` 开始写入严格 Thread sequence 的 canonical Rollout；历史 Thread
  明确标记为 `LEGACY_PROJECTION`，不伪造统一事件顺序；
- Transcript、客户端安全 Item 和工具账本转换为稳定、版本化 Rollout 记录；delta 不作为恢复事实；
- 纯函数 `RolloutReplayer`、schema 失败关闭、可丢弃 checkpoint 与 `checkpoint + tail` 一致性；
- Thread Rollback 只追加 marker 并隐藏模型可见历史，不删除 canonical 事实、不补偿外部副作用；
- Rollback marker、Transcript 可见性、`HISTORY_ROLLED_BACK` Item 和 Outbox 在同一 MySQL
  事务提交；
- SSE 以持久化 Item sequence 为游标，支持 `Last-Event-ID` 断线补发；Outbox 只负责提交后唤醒；
- 已有 Task attempt、Lease、Tool UNKNOWN 和恢复扫描继续承担进程强杀后的执行恢复。

MySQL sequence、事务 Outbox 和多 JVM 锁是 **Infinity 工程适配**。命令输出保持 Codex 公开
实现的有界结果语义；被预算截断的尾部不会进入 Rollout，也不自由扩展外部 Artifact 输出链。

### 验收标准

- 任意关键状态点强杀后可恢复；
- 非幂等工具不重复执行；
- Replay 重建的模型历史确定一致；
- SSE 重连不丢失终态事件；
- Rollback 的 marker、可见性投影、客户端 Item 与 Outbox 要么全部提交，要么全部回滚。

本轮没有运行 MySQL/Testcontainers 强杀矩阵，不能把代码审计或编译表述成数据库验收通过。详细
映射与测试矩阵见 `S6-CODEX-ROLLOUT-MAPPING.md` 和 `S6-ACCEPTANCE.md`。

## 阶段 7：Goal、Plan 与长任务延续（实现完成，待场景验收）

### Codex 对齐目标

```text
Goal Extension
create_goal / get_goal / update_goal
Thread Goal State
Goal Accounting
Internal Context Steering
Idle Continuation
update_plan
```

### 已实现范围

- 一个 Thread 当前最多一个跨 Turn Goal，状态严格保持 Codex 当前公开的
  `ACTIVE/PAUSED/BLOCKED/USAGE_LIMITED/BUDGET_LIMITED/COMPLETE`；
- `create_goal/get_goal/update_goal` 和 `update_plan` 工具契约；`create_goal` 是否适用由工具说明
  和系统/开发者指令约束，不增加关键词意图识别器；
- 模型只能用 `update_goal` 写 `COMPLETE` 或 `BLOCKED`，暂停、恢复和受限状态由用户或系统控制；
- Goal/Plan 当前投影与 canonical Rollout 同事务提交；`goalId + revision`、task attempt 和
  稳定 usage eventId 防止旧执行者晚到覆盖；
- 每个模型 Step 在 World State 中冻结 Goal identity；模型采样完成后按该 goalId 幂等记账；
- 达到显式 Token 预算时转为 `BUDGET_LIMITED`，并把预算提示作为
  `INTERNAL_CONTEXT` 投递到当前 Turn 的下一个安全采样点；
- ACTIVE Goal 在 Thread idle 后通过正常 Submission、Task、Lease、Harness 启动内部 continuation Turn；
- 用户更新 objective 时，活动 Turn 收到带 expectedTurnId 的内部 Steer；空闲 Thread 启动
  continuation。内部上下文与真实 `USER` Transcript/Item 明确区分；
- `update_plan` 保存 Task 当前完整步骤快照，最多一个 `IN_PROGRESS`；Plan 为空或完成不自动结束 Task。
- Harness 通过 Turn Error 生命周期扩展停止活动 Goal：明确硬额度进入 `USAGE_LIMITED`，其他
  不可重试或重试耗尽错误进入 `BLOCKED`；普通 429 与硬额度结构化错误严格分离。

Goal revision、MySQL 投影、跨 JVM continuation 去重和 `INTERNAL_CONTEXT` 持久化分类是
**Infinity 工程适配**。本阶段没有自行增加 Definition of Done 引擎、语义漂移评分器、意图
分类器或通用完成合同；Codex 当前通过 Goal 工具说明、内部 contextual fragment、状态机和后续
Turn 延续共同约束长任务，而最终事实质量仍需要工具结果和场景评测验证。

### 验收标准

- Goal 创建、部分更新、暂停、恢复、预算触达、完成和清除均有 canonical 记录与当前投影；
- objective 更新在活动 Turn 中形成内部 Steer，在 idle 时形成新 continuation Turn；
- 恢复后 ACTIVE Goal 可重新进入正常 Runtime，非 ACTIVE Goal 不自动继续；
- 同一个 usage event 不重复计费，旧 goalId 的晚到用量不污染新 Goal；
- 模型不能把预算耗尽或单次工具成功直接当作目标完成；只有显式 `update_goal COMPLETE` 才结束 Goal；
- Plan 完成不等于 Task 或 Goal 完成。
- 终止性 Turn Error 必须停止同一采样 Goal，旧 Turn 不得阻塞后来替换的新 Goal。

本轮没有执行真实模型长时间场景测试；阶段七只能声明实现收口，不能声明与 Codex 产品质量等价。
详细映射与测试矩阵见 `S7-CODEX-GOAL-MAPPING.md` 和 `S7-ACCEPTANCE.md`。

## 阶段 8：Context Compaction（实现完成，待场景验收）

### Codex 对齐目标

```text
Local/Remote Compaction
Compaction Prompt
Replacement History
Token Budget
```

### 已实现范围

- Token Budget 与触发阈值；
- 本地和远端压缩适配；
- 结构化保留 Goal、约束、决策、验证事实和未完成事项；
- 压缩前后 Replacement History；
- 压缩失败、重试和回退；
- 压缩后的模型上下文重建。

实现保持 Codex 的 Step 安全点、完整工具边界、Replacement History 和失败回退语义。
canonical Rollout 不删除；MySQL 条件安装与可见性投影是 **Infinity 工程适配**。当前
Remote 模式只保留真实适配端口；没有跨供应商原生 compact 协议时回退 Local，不伪造能力。

### 验收标准

- Compaction 后仍保留关键约束、失败尝试和未完成计划；
- 工具调用与结果配对不被破坏；
- 压缩前后的目标完成判断一致；
- 压缩失败不会损坏原始 Rollout；
- 长任务可以跨多次压缩继续执行。

本轮未运行真实模型长上下文场景；详细映射与待执行矩阵见
`S8-CODEX-COMPACTION-MAPPING.md` 和 `S8-ACCEPTANCE.md`。

## 阶段 9：长期记忆（实现完成，待场景验收）

### Codex 对齐目标

```text
Memory Extraction
Global Consolidation
Memory Summary
Read Path
Staleness Verification
```

### 已实现范围

- 从已完成 Rollout 提取可复用记忆候选；
- 串行全局整合和去重；
- 记忆摘要、详细记忆和来源引用；
- 按任务相关性渐进读取；
- 过期、冲突和错误记忆的验证与淘汰；
- 与显式用户输入、项目指令和实时工具结果的优先级边界。

Phase 1 使用候选独立租约和有界后台执行器；Phase 2 使用全局单租约。初始上下文只注入
紧凑摘要，正文通过 `search_memory/read_memory` 渐进读取。MySQL Summary/Document/Citation
是多 JVM **Infinity 工程适配**，不是 Codex 原生文件结构的一比一翻译。

### 验收标准

- 不把单次失败输出直接提升为长期事实；
- 记忆写入和整合可恢复且不会重复应用；
- 任务无相关记忆时不污染上下文；
- 使用记忆时可以追溯来源并重新验证易变事实；
- 用户当前指令始终高于历史记忆。

本轮未运行真实模型和 MySQL 记忆场景；详细映射与待执行矩阵见
`S9-CODEX-MEMORY-MAPPING.md` 和 `S9-ACCEPTANCE.md`。

## 阶段 10：Tool、Skill、MCP 与上下文扩展（实现完成，待场景验收）

### Codex 对齐目标

```text
Tool Registry
Progressive Skill Loading
MCP Tools
Web Search
Context Sources
```

### 已实现范围

- 大规模工具目录、命名空间和能力过滤；
- Skill 元数据发现与渐进加载；
- MCP Client 与工具适配；
- Web Search、RAG 和知识源作为受控 Context Source；
- 工具选择失败的模型可见反馈；
- 工具、Skill 和外部上下文统一经过 Policy、预算与审计边界。

工具目录支持 DIRECT/DEFERRED/HIDDEN；`tool_search` 的激活从下一 Step 生效且恢复时保留
原 Step 目录语义。Skill 只预载元数据；MCP 使用官方 Java SDK 连接 Streamable HTTP Server；
Web/RAG/知识库只定义真实 Provider SPI，没有配置实现时不注册假工具。Deep Research 属于更上层
研究编排，不因 Context Source SPI 而宣称已完成。

### 验收标准

- 模型只看到当前任务有资格使用的工具和 Skill；
- Skill 未被选择时不加载正文；
- MCP、RAG 和 Web 结果不能提升系统权限；
- 工具不可用、参数错误和协议失败能反馈给模型继续修正；
- 大规模目录下工具选择具备固定评测集。

本轮已完成生产源码真实编译，但未运行 MCP Server、真实 Web/RAG 或工具选择评测。详细映射与
待执行矩阵见 `S10-CODEX-EXTENSIONS-MAPPING.md` 和 `S10-ACCEPTANCE.md`。

## 阶段 11：Codex Subagent、ReviewTask 与隔离工作区（实现完成，待场景验收）

### Codex 对齐目标

```text
AgentControl / Parent-Child Thread Tree
spawn_agent / send_message / followup_task
wait_agent / list_agents / interrupt_agent
History Fork
Shared Agent Limits
Review Task
Host Worktree Isolation
```

### 已实现范围

- 子代理是完整 `AgentThread` 和 Agent Runtime，不是普通函数或通用 Task DAG 节点；
- 根 Agent 树持久化父子关系、规范任务路径、总量、嵌套深度和共享执行许可；
- 只公开 Codex v2 的六个协作工具，不增加通用编排动作；
- `send_message` 只写 Mailbox；`followup_task` 按活动状态选择 Steer 或新 Turn；
- `wait_agent` 返回紧凑游标信息，不把消息正文作为工具结果重复塞入上下文；
- 历史支持 none/all/last N，当前以过滤后的低信任上下文片段回放；
- Git Worktree 路径由控制面配置和子 Thread ID 推导，模型不能提供绝对路径或 Git 参数；
- 控制面重启从持久化节点恢复 Worktree 注册，无法恢复时失败关闭；
- `TaskKind.REVIEW` 使用独立 `ReviewSessionTask`，工具目录只保留只读并排除协作工具；
- 根树并发达到上限时可取消等待共享许可，不把瞬时背压直接判定为失败。

Worktree 供应和 MySQL 根树存储是 **Infinity 工程适配**。Commit/Push 继续使用阶段五的受控
执行工具、Policy 和 Approval；PR/CI 只有配置真实 MCP 或连接器时存在，不在 Runtime 中伪造
GitHub 产品能力。

### 验收标准

- 子 Agent 不共享可写目录，重启后不会回退到父目录；
- Mailbox 当前 Turn/下一 Turn 语义确定且幂等；
- 路径、总量、深度和执行许可在持久化层原子裁决；
- 中断与完成竞争只有一个终态，晚到回调不重复完成；
- REVIEW 不能看到写入、网络或协作工具；
- Commit/Push 经既有 Policy；PR/CI 仅在真实外部能力存在时验收。

详细映射与待执行矩阵见 `S11-CODEX-SUBAGENT-MAPPING.md` 和 `S11-ACCEPTANCE.md`。

## 阶段 12：生产治理（实现基线完成，待基础设施验收）

### Codex 参考边界

```text
Shared Agent / Rollout Budget
Runtime Observability
Capability and Secret Boundaries
Agent Evals
```

多租户表、Kubernetes、Secret Broker、企业计费和灰度系统不能从 Codex 开源 Core 证明，
均明确标记为 **Infinity 工程适配**。

### 已实现范围

- Thread 固定 `TenantRef`，同步入口和后台恢复的租户来源分离；
- Facade 跨租户查询失败关闭，配额和用量按租户持久化；
- Task 并发 lease、每日 Token/成本累计和模型价格策略；
- Usage 稳定事件 ID 防止重试或晚到回调重复计费；
- Task 级 `SecretBroker` 端口，值不持久化；
- Runtime Telemetry SPI 与 Micrometer/OpenTelemetry 适配；
- 固定 Eval 证据、模型版本激活和回滚门禁；
- 不含明文 Secret、root 容器和 Docker Socket 的 Kubernetes 安全模板；
- 既有 Tool Ledger、Approval、Rollout 与 Governance Audit 共同还原授权和执行路径。

### 验收标准

- 租户数据和凭证隔离；
- 并发配额原子，Token/成本幂等计量且后续调用可阻断；
- Secret 值不进入日志、数据库、Rollout 和审计；
- 模型或 Prompt 升级必须通过固定 Evals；
- 审计可联合还原每个 Tool 的授权和执行路径；
- Kubernetes 安全边界在目标集群真实验证。

一次已经发出的供应商调用可能造成最多一次用量超调；没有精确 tokenizer 和供应商预授权协议
时，不宣称成本能够零超调。详细边界和测试矩阵见
`S12-PRODUCTION-GOVERNANCE-MAPPING.md` 与 `S12-ACCEPTANCE.md`。

阶段 1—12 的整体 Codex 对齐、复杂度、异步和重复校验审计见
`ARCHITECTURE-AUDIT-S12.md`。
