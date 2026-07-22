# S4.1 Codex 参考语义与 Infinity Agent 映射

> 本文记录 S4.1 当时的同步模型边界。S4.2 已增加真实流式协议，当前语义见
> [S4.2 Codex 流式模型语义映射](S4-2-CODEX-STREAMING-MAPPING.md)。

## 1. 文档目的

Infinity Agent 用于学习 Codex 的 Agent 架构，不以逐类翻译 Rust 源码为目标，也不凭空增加产品能力。
本项目先提取 Codex 开源代码中可以验证的运行语义，再用 Java 表达相同职责；只有分布式部署、
MySQL 持久化等 Codex 本地开源 Runtime 没有直接对应物的内容，才作为工程适配单独标注。

本轮参考的 Codex 开源基线为：

```text
仓库：https://github.com/openai/codex
提交：5c0e582c59892dbec89af78ae62c784d3da6c9cb
```

中断语义在实现修复时额外复核了更新基线：

```text
提交：56395bddaf26eb2829387ca6a417bf9128e5b239
```

主要参考路径：

```text
codex-rs/core/src/tasks/mod.rs
codex-rs/core/src/session/mod.rs
codex-rs/core/src/session/input_queue.rs
codex-rs/core/src/session/turn.rs
codex-rs/core/src/tools/parallel.rs
codex-rs/core/src/context_manager/history.rs
codex-rs/core/src/context/world_state/mod.rs
codex-rs/core/src/context/world_state/agents_md.rs
codex-rs/core/src/agents_md.rs
codex-rs/protocol/src/protocol.rs
codex-rs/core/src/client_common.rs
codex-rs/core/src/client.rs
codex-rs/core/src/session/turn_context.rs
codex-rs/core/tests/suite/resume.rs
codex-rs/app-server/README.md
codex-rs/app-server/tests/suite/v2/turn_interrupt.rs
```

## 2. 映射原则

每项设计使用以下三种标签：

- **Codex 参考语义**：能从上述公开源码验证的行为；
- **Infinity Java 表达**：用 Java 类型表达相同职责，名称不要求完全一致；
- **Infinity 工程适配**：为了 MySQL、多进程或远程 Worker 增加的实现，不能描述为 Codex 原生设计。

## 3. Runtime 与任务生命周期

| 主题 | Codex 参考语义 | Infinity Java 表达 | 工程适配或边界 |
|---|---|---|---|
| 任务外壳 | `SessionTask` 保持小接口；Session 负责启动、持有取消令牌并在结束时清理活动任务 | `SessionTask`、`AgentHarness`、`AgentTaskScheduler` | `AgentHarness` 是职责聚合名称，不声称 Codex 存在同名单类 |
| 活动轮次 | Session 在锁保护下保存 Active Turn，并校验活动任务与期望 Turn ID | Thread 的 Active Task、Turn 与 Task 关联校验 | MySQL 唯一约束和事务是多进程适配 |
| Steer | 输入先追加到活动 Turn 的 pending input；只在模型采样安全点吸收 | `SessionSubmissionLoop` 入队，`RegularSessionTask` 在 Step 边界领取 | 持久化 Inbox、`PENDING/CLAIMED/APPLIED` 是崩溃恢复适配 |
| 中断 | 取消令牌只接受一次取消；等待协作式退出，必要时强制终止；最终发布一个中断终态并保留中断事实 | `requestTaskInterruption`、`CancellationSignal`、调度器中断、`CONTEXT + <turn_aborted>` | `INTERRUPTING`、task attempt、取消请求 Item、跨 JVM 中断与 Lease Heartbeat 是部署适配；项目没有虚构独立的 `INTERRUPTION_MARKER` 类型 |
| 终态 | Task 结束后由 Session 统一收尾活动任务 | Harness 统一完成 Task、Turn、Thread 和终态 Item | 多表原子事务是 MySQL 一致性适配 |

### 3.1 Steer 必须保持的顺序

```text
确认存在匹配的 Active Turn
    ↓
把输入写入 Pending Input
    ↓
模型采样到达安全点
    ↓
领取输入并写入模型历史
    ↓
确认历史写入后标记 APPLIED
```

不能先删除输入再追加 Transcript；否则进程在两步之间退出会永久丢失用户输入。
也不能在任务终态已经确定后把输入投递给旧任务。
Infinity 因而只允许 `submitTurn → SessionSubmissionLoop` 这条公开输入路径，不提供直接写
Steer Inbox 的旁路 API；这是对 Codex Session Submission 顺序边界的 Java 表达。

Java 队列中的 `CompletableFuture` 只承载 Submission 决策回执。`processSubmit` 是唯一正常
完成点，内部 START、STEER 和冲突补偿方法返回普通 `SubmissionReceipt`；Task 真正执行完成
由 Scheduler 的 `TaskHandle` 表达。两类 Future 不混用，避免把“已接收输入”误认为
“Turn 已经执行完成”。

控制面对外只提供异步 `POST /threads/{threadId}/turns` 并返回 202 回执，不提供等待本地
Future 的 `/turns:run`。Codex app-server 的 Turn 启动与后续 Item 通知也是分离的；Infinity 的
HTTP 路径与状态码是 Java 控制面表达，不声称是一比一翻译。

Start 与 Steer 在进入 Submission Loop 前共用 `RunTurnCommand`：超过 `1 << 20` 个 Unicode
code point 使用 Codex 公开的 `input_too_large` 及 `max_chars/actual_chars`；缺失或空白输入使用
Infinity 工程适配码 `input_required`。拒绝发生在 Turn/Task/Transcript/Inbox/Item mutation 前，
错误和日志只携带字符数量，不携带正文。

控制面 Facade 不再提前查询 Thread。`AgentRuntime.submitTurn` 负责 Runtime 命令边界的存在性
校验；新 START 随后仍由 Store 在 Active Turn 事务中锁定并裁决 Thread 状态。前者负责稳定
命令错误，后者负责并发一致性，两者不是同一层的重复校验。HTTP 仅把 Runtime 的
`AgentThreadNotFoundException` 映射为 404。

Codex 的 fresh turn input 还有两个必须保留的顺序：先把当前 World State 写入历史，再记录
fresh input；并且 fresh input 至少完成一次 sampling 后，才允许领取 pending input。
Infinity 在首次 `prepareModelStep` 事务中按 `CONTEXT → USER` 写入，并依据持久化的模型输出
判断是否可以领取 Steer。这个判断不能只保存在 JVM 布尔值中，否则崩溃恢复会改变输入顺序。

### 3.2 跨 JVM START/STEER 裁决

Codex 可验证的参考语义是：Session 在同一个 Submission 顺序边界内判断启动 Turn 或把输入
追加到 Active Turn。Infinity 部署多个 JVM 后，本地单线程循环无法覆盖跨节点竞争，因此使用
以下 **Infinity 工程适配**，不描述成 Codex 的数据库实现：

```text
两个节点首次都读到无 Active Turn
    ↓
MySQL Thread 行锁与 active_task_id 只允许一个 START 提交
    ↓
失败节点收到 ActiveTaskConflictException（不是 SQL 文本识别）
    ↓
重读一次当前 Active Turn，并条件投递一次 Steer
```

只允许明确的活动槽位裁决进入该补偿路径。数据库不可用、事务回滚、数据约束损坏或其他异常
保持失败；若重读后胜出任务已经结束，也保留原冲突失败，不循环寻找后续 Turn。这一限制保持
Codex 的“输入属于当时 Active Turn”语义，避免在跨节点抖动时把输入漂移到不同任务。

### 3.3 中断请求与终态分层

更新基线的 `codex-rs/core/src/tasks/mod.rs` 表明：Session 取走当前 Active Turn 后先请求取消；
取消令牌已经处于取消状态时直接返回，避免重复执行取消生命周期；宽限期后仍未结束才强制终止。
随后 Codex 先记录模型可见的 interrupted-turn 上下文并 flush，再发送一次 `TurnAborted`，最后
flush 终态事件。App Server 协议也要求客户端把后续 `turn/completed(status=interrupted)` 视为
权威终态，而不是把 `turn/interrupt` 请求返回当成 Turn 已完成。

Infinity 保留这两个层次：

```text
接受中断请求
    ↓
原子提交 INTERRUPTING + TASK_CANCELLATION_REQUESTED
    ↓
协作式取消，必要时强制终止
    ↓
原子提交 <turn_aborted>、Task/Turn/Thread 终态与 TURN_INTERRUPTED
```

`requestTaskInterruption` 使用 task attempt fencing。相同 attempt 的并发或重复请求只追加一条
取消审计事实；旧 attempt、终态任务或失去状态竞争时不补写。MySQL 的 Task→Thread 行锁、
`INTERRUPTING` 状态和 `TASK_CANCELLATION_REQUESTED` Item 都是明确的 **Infinity 工程适配**，
用于在多 JVM 中保存 Codex 的单次接受取消与单一终态语义，不声称 Codex 存在同名事务或表。

## 4. 模型输出与 Tool Harness

| 主题 | Codex 参考语义 | Infinity Java 表达 | 工程适配或边界 |
|---|---|---|---|
| 输出顺序 | 模型 Output Item 按收到顺序进入历史，工具调用由相应 Item 派发 | `ModelOutputBatch` 原子持久化 Transcript、工具调用清单与 Step 状态；`ToolCallRuntime` 随后按调用创建 Tool Ledger | MySQL 原子批次保证“可恢复事实先于副作用”；派发前崩溃时从 Transcript 重建待执行工具调用 |
| 并行工具 | 支持并行的工具持有读锁；排他工具持有写锁 | `ToolExecutionGate`、`PARALLEL_SAFE`、`EXCLUSIVE` | 模型不支持并行工具时，当前批次统一串行执行 |
| 单一结果 | 并发工具路径用终态标记避免重复提交结果 | Tool Ledger 使用条件更新保护单一终态 | 数据库 CAS 是跨线程、跨进程适配 |
| 取消 | Codex 本地工具任务观察取消后返回中断结果 | 未跨派发边界可 `ABORTED` | 已跨远程/外部副作用边界且无法确认结果时使用 `UNKNOWN`，这是分布式不确定性适配 |
| 超时 | 工具执行受取消与超时约束 | 先持久化 `FAILED/UNKNOWN`，再取消执行 Future | 防止晚到成功覆盖已经公布的终态 |

模型返回最终响应时，Infinity 先把输出与 Step=`FINAL_READY` 原子提交，再由
`finalizeFinalResponse` 在 Task/Thread 行锁保护的单一事务中完成 Step、推进任务进度并裁决
Task/Turn/Thread。晚到 Steer 已经入队时，该事务仍提交 Step 与 `STEP_COMPLETED`，但保持聚合
运行并返回 `INPUT_PENDING`；没有待处理输入时，同一事务同步完成聚合并释放 Active Turn。

该状态和原子收口命令是 MySQL 崩溃恢复适配：它表示 Codex sampling 已完成、Turn 完成回调
尚未结束的窗口，不声明 Codex 使用同名状态或事务。恢复器只重放持久化文本，再进入同一
原子收口，不调用模型。崩溃留下的其他未完成 Step 会先终止，再使用
`max(step.sequence) + 1` 分配下一采样序号，避免 attempt 迁移后复用旧序号。

### 4.1 非正常 Responses 终态

本轮对照的 Codex 参考版本为官方仓库提交
`56395bddaf26eb2829387ca6a417bf9128e5b239`：

- `codex-rs/codex-api/src/sse/responses.rs` 在约 334 行把已完成输出项交付为
  `ResponseEvent::OutputItemDone`；在约 387–438 行把 `response.failed`、
  `response.incomplete` 与 `response.completed` 分成不同终态，前两者不会生成正常完成事件；
- `codex-rs/core/src/session/turn.rs` 在约 2055 行先处理 `OutputItemDone`，但只在约
  2287 行的 `ResponseEvent::Completed` 分支形成正常采样终点；在 completed 前断流也是错误。

因此 Infinity 不把 `MAX_OUTPUT/FAILED` 当成 `FINAL` 或 `TOOL_CALLS`。协议适配器只保留
已完成文本与明确完成的 Provider State，并删除该响应中所有 Tool Call；
Runtime 返回 `MODEL_MAX_OUTPUT_REACHED` 或 `MODEL_RESPONSE_FAILED`，不把已返回的终态伪装成
可重试传输异常。

Responses 的 `incomplete` 还必须读取官方 `incomplete_details.reason`：只有
`max_output_tokens` 映射为 `MAX_OUTPUT`；`content_filter`、缺失或未知 reason 均在输出进入
Runtime 前失败关闭。这样可以避免把内容策略终止错误解释成普通输出预算耗尽。

Codex 开源 Runtime 的 SSE 错误分类与重试策略比上述统一停止原因更细；Infinity
当前的多供应商同步网关无法证明两者完全同构，所以“已完成项 + 失败终态 +
默认不重试”是明确的 **Infinity 协议统一适配**，不描述成 Codex 一比一实现。
为支持 Java/MySQL 跨进程恢复，`finalizeModelResponseFailure` 把已完成项、FAILED Step、
Task/Turn/Thread 终态和 ERROR Item 放入单一事务。这个数据库事务也是
**Infinity 工程适配**，目的是消除“输出已持久化，但任务仍可恢复重采样”的崩溃窗口。

### 4.2 Tool Dispatch Boundary

```text
PLANNED
  └── 尚未调用 Handler，可确认未产生副作用，取消后为 ABORTED

RUNNING
  └── 已调用 Handler，若中断后无法确认结果，则为 UNKNOWN
```

`UNKNOWN` 不是 Codex 本地工具中断状态的机械翻译，而是 Infinity Agent 支持远程 Worker 和崩溃恢复时
必须显式表达的执行事实。非幂等 `UNKNOWN` 工具禁止自动重放。

### 4.3 Turn 模型信息与供应商状态

| 主题 | Codex 参考语义 | Infinity Java 表达 | 当前边界 |
|---|---|---|---|
| 模型信息 | Turn Context 持有具体 `ModelInfo` | Turn 创建时转换为持久化 `TaskModelSnapshot`，采样时从快照重建 `ModelInfo` | 无 Provider 凭证快照是 MySQL 跨进程恢复的 Infinity 工程适配 |
| 基础指令 | `Prompt.base_instructions` 进入 Responses 顶层 `instructions`；`SessionMeta.base_instructions` 保存恢复事实，恢复切换模型的测试要求基础指令保持；公开注释说明更老 Session 缺失时可由当前模型目录回退渲染 | `ModelInfo/TaskModelSnapshot/ModelRequest.baseInstructions` 按原文冻结；Responses 映射到顶层 `instructions`，Chat 按显式 Profile 映射 `system/developer` | MySQL V8、Chat 兼容映射和环境变量配置是 Infinity 工程适配；V8 前任务选择 fail-closed 而非 Codex 的旧 Session 回退，因为多供应商节点无法证明当前 Prompt 等于历史事实；没有复制或猜测 Codex 的实际 Prompt 正文 |
| Provider | Turn Context 同时持有当前 Model Provider | 快照保存不含 API Key 的 Route 指纹；恢复节点先校验当前路由兼容，再使用本节点 Provider 客户端 | API Key 轮换不漂移；端点、超时或协议变化必须阻断 |
| 协议并行 | `ModelInfo` 决定是否告诉模型可并行调用工具 | `ModelCapabilities.parallelToolCalls` | 与 Runtime 本地工具执行栅栏完全分离 |
| 推理状态 | Responses 历史保留 reasoning item，并请求 encrypted content | 有序 `ModelProviderStateOutput/ProviderStateMessage` | Chat `reasoning_content` 是多供应商的 Infinity 适配，必须显式配置 |

Infinity 通过 V7 将 `ModelRef`、协议名、四个能力位、协议 Profile 指纹与 Provider Route 指纹
随 Task 持久化，并通过 V8 增加可信基础指令正文。恢复认领 Lease 前先校验当前节点兼容；模型删除、
基础指令或任一执行契约字段漂移时不调用供应商，并稳定归类为 `MODEL_CONFIGURATION_DRIFT`。
V8 前任务没有可信基础指令事实，不能从当前配置回填，因此统一标记 `LEGACY_UNAVAILABLE` 并
fail-closed。该方案保留 Codex TurnContext 与 Session base instructions 的恢复语义，但关系字段、
跨节点兼容检查与旧数据迁移均属于 Infinity 工程适配。

基础指令和仓库项目指令是两个不同信任层。前者由受信控制面配置并进入协议最高可信指令入口；
后者继续作为不可信上下文型 User 内容。基础指令不进入普通 Transcript、结构化日志或安全摘要，
任务指纹只使用其 SHA-256。Infinity 不提供内置默认 Prompt，也不把公开源码中无法确认的 Codex
实际指令正文补写到项目中。

控制面准入只查询 `ModelInfoCatalog.require(ModelRef)`；`ModelProviderCatalog` 仅表示供应商可发现，
不能授权未知模型。精确校验先于 Workspace 解析与 Thread 持久化，失败请求不留下外部状态。

## 5. Context Harness 与 World State

| 主题 | Codex 参考语义 | Infinity Java 表达 | 当前边界 |
|---|---|---|---|
| 捕获时机 | World State 在实际模型采样边界进入 Context，不用任务创建前的观察替代本次采样事实 | `prepareModelStep` 捕获并持久化 Step 级 `WorldStateSnapshot`，随后才发起模型请求 | Task 创建不读取世界状态；恢复和漂移判断只使用对应 Step 的持久化快照 |
| 历史基线 | `ContextManager` 保存 `world_state_baseline`，历史重写时重置基线 | 持久化 `WorldStateSnapshot` 与 Section | 必须补齐删除、替换和重建基线语义 |
| 状态差异 | World State 使用稳定 Section ID；更新可以是完整快照或 RFC 7386 Merge Patch，并由各分区渲染模型差异 | 稳定 Section ID、比较状态和完整分区替换 | 当前分区结构尚未采用 JSON Merge Patch，但替换和删除语义必须完整表达 |
| AGENTS 角色 | AGENTS 作为上下文型 User 内容进入历史 | 项目指令必须作为上下文消息进入模型历史 | 不能把仓库内容升级为 Developer 指令 |
| AGENTS 变化 | 新内容明确声明替换旧内容；删除时明确声明旧规则不再适用 | 为 `project-instructions` 生成替换/删除提示 | 需要与持久化基线同步提交 |
| 压缩 | 历史压缩或重写后重新建立 World State 基线 | 后续 Compaction 阶段实现 | 当前阶段不得宣称已经支持自动压缩恢复 |

早期 Infinity 版本在 Task 创建时预捕获 `initial_workspace_revision`，但该值既没有进入模型请求，
也没有参与恢复或工具执行裁决，反而容易被误解为真实采样快照。当前实现已经删除这条旁路，
并通过 V9 只做增量 Schema 清理；V2 历史 Migration 保持不变。Task/Step/MySQL 结构属于
**Infinity 工程适配**，这里对齐的是 Codex“上下文事实属于实际采样边界”的职责与顺序，
不声明 Codex 使用相同字段或数据库迁移。

### 5.1 AGENTS.md 发现规则

Codex 当前公开实现按以下顺序从仓库根目录走向当前工作目录：

```text
根目录
  ↓
中间目录
  ↓
当前工作目录
```

同一目录选择优先级为：

```text
AGENTS.override.md
    >
AGENTS.md
    >
配置的后备文件名
```

总字节预算也按根目录到当前目录依次消耗。因此 Infinity Agent 不把预算改成“深层目录优先”；
更深层指令通过后出现的上下文顺序覆盖前层，而不是抢占读取预算。

Codex 当前实现允许读取符号链接形式的 AGENTS 文件。Infinity Agent 若继续拒绝符号链接，必须在安全文档中
标记为本地工作区加固策略，而不能描述成 Codex 原始行为。

## 6. 持久化、恢复与调度

Codex 开源 Runtime 以 Rollout/History 重放恢复会话。Infinity Agent 目前面向 Spring Boot、MySQL 和未来远程
Worker，因此保留以下工程适配：

- Task Attempt/Fencing Token，阻止旧 Worker 覆盖恢复后的新 Attempt；
- Active Task 唯一约束，阻止同一 Thread 同时启动多个活动任务；
- Lease、Heartbeat 与 Recovery Claim；
- 控制面启动扫描与周期恢复扫描；
- Tool Ledger 条件终态更新；
- 跨表终态事务；
- 持久化 Pending Input Inbox。

这些适配必须遵守 Codex 的任务、输入、安全点、历史和工具边界，但不应反向包装成 Codex 开源代码中的
同名组件。

恢复认领也遵守这一边界。Codex 可验证的参考语义是：Session 持有活动任务所有权，取消或结束后统一
收口，并通过 Rollout/History 保留模型可见事实。Infinity 的 `beginTaskRecovery` 则是明确标注的
**Infinity 工程适配**：它在一个 MySQL 事务内同时接管 Task/未完成 Step/Tool Ledger，推进
Turn/Thread，写入 `RECOVERY_STARTED`，并把已经派发但失去结果的 `RUNNING` 工具标记为
`UNKNOWN`。Task attempt、Lease、跨表事务和 `UNKNOWN` 均不宣称是 Codex Rust Runtime 的
同名实现；它们用于在多 JVM 与未来远程 Worker 场景中保持上述所有权、历史和副作用边界。

为避免测试与生产语义分叉，`AgentStateStore` 不再提供无 attempt fencing 的逐表兼容写接口。
内存实现同样只接受聚合命令，并模拟 MySQL 唯一约束与原子可见性，而不是为测试保留更宽松的旁路。
`finalizeFinalResponse` 也遵循这一规则：FINAL_READY Step→COMPLETED、
`lastCompletedStep`、Step Item 与最终 Turn 裁决不能拆成两个可独立提交的调用。

### 6.1 仓库文本搜索的 Java 安全适配

Codex 参考实现更偏向固定的 file-search/`rg` 搜索语义。Infinity Agent 在 Java 工作区服务中使用 RE2J 约束现有正则搜索的最坏执行时间，这是 Java 技术栈的安全适配，不是 Codex 原生依赖，也不构成新增产品能力。

## 7. 当前明确不实现的内容

S4.1 只修复现有阶段的正确性，不新增下列能力：

- Compact、Rollback、Review 等新 Task 类型；
- MCP、Skills、插件或多 Agent Mailbox；
- Shell、文件修改、Docker Sandbox；
- 自动 PR、云调度或定时任务；
- OpenAI 托管工具；
- 未经官方源码或协议验证的“智能上下文算法”。

Durable Goal、Plan、Definition of Done 与 Goal Checkpoint 也不属于 S4.1。后续阶段已经按
职责拆分：阶段 6 只建设 Rollout、Replay 与崩溃恢复；阶段 7 建设 Goal、Plan、Steer 后的
目标修订和完成裁决；阶段 8 再建设 Context Compaction。目标及约束必须是可持久化、可修订
和可重放的事实，压缩后仍可恢复；不得用一个自行推断用户意图的“语义漂移检测器”替代
Codex 已公开的 Plan、同会话 Steer、上下文延续和完成判断语义。结构化 Goal 与
Definition of Done 属于 Infinity 工程适配，不能描述成 Codex 已公开的同名组件。

当后续阶段实现这些能力时，必须先补充 Codex 参考路径、可验证语义、Infinity Java 表达和有意差异，
再进入代码开发。
