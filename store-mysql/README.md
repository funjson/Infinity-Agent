# store-mysql

## 1. 模块职责

该模块使用 MySQL InnoDB、Spring JDBC 和事务模板实现 `AgentStateStore`、canonical
`RolloutStore`、`GoalStore`、`PlanStore`、审批、Outbox 和回滚端口，为 Runtime 提供持久化
状态、条件更新、任务 Lease、工具账本、输入队列以及长期目标与计划投影。

## 2. 架构位置

```text
agent-runtime / agent-goal / agent-rollout / policy-engine
        │ Store Ports
        ▼
MySqlAgentStateStore / MySqlGoalStore / MySqlPlanStore
MySqlRolloutStore / MySqlApprovalStore / MySqlThreadRollbackStore
        │
        ▼
MySQL InnoDB + Flyway
```

## 3. 包结构

```text
dev.infinityagent.store.mysql
├── config
│   └── MySqlStoreConfiguration
└── repository
    ├── MySqlAgentStateStore
    ├── MySqlRolloutStore / MySqlRolloutAppender
    ├── MySqlGoalStore / MySqlPlanStore
    ├── MySqlGoalPlanRolloutWriter / GoalPlanRolloutPayloadCodec
    ├── MySqlApprovalStore
    ├── MySqlThreadRollbackStore
    └── MySqlEventOutboxStore
```

## 4. 核心类

| 类 | 职责 |
|---|---|
| `MySqlStoreConfiguration` | 通过 Spring JDBC 和事务管理器注册 MySQL 状态存储 Bean。 |
| `MySqlAgentStateStore` | 实现 Thread、Turn、Task、Step、Transcript、Item、ToolExecution、Lease 和 QueuedInput 的全部读写及 CAS，并提供带租户和数量上限的客户端历史查询。 |
| `MySqlCollaborationStore` | 使用根树行锁保存 Subagent 节点、执行许可和幂等 Mailbox。 |
| `MySqlGovernanceStore` | 使用租户行锁保存 Task 配额、用量、Eval、发布状态和安全审计。 |
| `MySqlRolloutStore` | 提供 canonical Rollout 查询、普通追加和 Replay checkpoint 端口；分页使用同一事务捕获 head，并以 `sequence <= head` 限定页面。 |
| `MySqlRolloutAppender` | 在调用方事务中执行第二层 schema/type/载荷准入、分配严格 Thread sequence，并隔离普通追加与专用回滚追加。 |
| `MySqlGoalStore` | 以 goalId/revision CAS 维护当前 Goal，支持已有 Goal 的正文/状态/预算部分更新、按采样 goalId 幂等应用 Turn Error，并与 Goal Rollout 事实同事务提交。 |
| `MySqlPlanStore` | 以 revision CAS 替换 Task Plan header 和全部有序 items，并同事务追加 Plan 事实。 |
| `MySqlGoalPlanRolloutWriter` | 固定 Goal/Plan 的 Thread head 锁、Event Log 模式检查和 canonical 追加边界。 |
| `GoalPlanRolloutPayloadCodec` | 使用稳定版本化文本编码 Goal/Plan 事件；控制面 Patch 同时保存字段存在标记和完整结果，用户正文采用 Base64 保真。 |
| `MySqlApprovalStore` | 原子保存 Tool Approval、Task 挂起/恢复和对应 Rollout/Item。 |
| `MySqlThreadRollbackStore` | 原子追加 Rollback Marker、隐藏回滚 Transcript，并写入安全 `HISTORY_ROLLED_BACK` Item 与 Outbox。 |
| `MySqlEventOutboxStore` | 认领并确认事务提交后的客户端安全事件。 |
| `OutboxEvent` | 保存已提交客户端 Item 的唤醒游标、投递状态和认领信息，不包含 canonical 载荷。 |
| `MySqlMemoryStore` | 实现记忆候选租约、全局整合租约、摘要、文档、引用和渐进读取投影。 |
| `MySqlToolActivationStore` | 保存 Thread 延迟工具激活及首次来源 Step，支持未完成搜索 Step 的一致恢复。 |

## 5. 数据表

| 表 | 作用 |
|---|---|
| `agent_thread` | 会话、当前模型配置、逻辑工作区、相对工作目录与唯一 `active_task_id`。 |
| `agent_turn` | 用户或 Runtime 内部 contextual input 发起的轮次，并通过 `input_kind` 保留来源。 |
| `agent_item` | 面向客户端和审计的追加事件。 |
| `agent_task` | 任务状态、Lease、attempt、进度和无凭证模型执行契约；不保存动态工作区修订。 |
| `agent_step` | 每次模型采样的快照、实际 Workspace 修订和状态。 |
| `agent_transcript` | Provider 无关的模型历史，并以 `task_attempt` 隔离晚到写入。 |
| `agent_tool_execution` | 工具派发边界、Task attempt、工具重试 attempt、参数原文、幂等性和终态。 |
| `agent_input_queue` | 绑定目标 Task attempt 的持久化用户/内部 contextual Steer 收件箱及处理状态。 |
| `agent_context_snapshot` | 每个 Step 实际使用的世界状态版本和整体指纹。 |
| `agent_context_section` | 世界状态分区顺序、比较状态、模型文本和分区指纹。 |
| `agent_rollout_record` | canonical 追加事实；Goal/Plan 当前表不是它的替代品。 |
| `agent_replay_checkpoint` | 可删除、可重建的 Replay 性能检查点元数据。 |
| `agent_event_outbox` | 事务提交后发布客户端安全 Item 的 Outbox。 |
| `agent_thread_goal` | 每个 Thread 当前唯一 Goal、状态、预算、累计用量和最后 Rollout sequence。 |
| `agent_task_plan` | 每个 Task 最近完整 Plan header 和最后 Rollout sequence。 |
| `agent_task_plan_item` | 当前 Plan 的有序完整步骤列表。 |
| `agent_context_compaction` | 已安装压缩记录、被替换可见范围、摘要及安装 attempt。 |
| `agent_memory_candidate` | Rollout 记忆候选、Phase 1 租约、尝试次数和结构化提取。 |
| `agent_memory_consolidation_lease` | Phase 2 全局单租约。 |
| `agent_memory_summary` | 初始上下文使用的紧凑记忆路由摘要。 |
| `agent_memory_document` | 可渐进搜索/读取的 ACTIVE、STALE 或 RETIRED 记忆。 |
| `agent_memory_citation` | 记忆文档的有序来源引用。 |
| `agent_tool_activation` | Thread 已激活 DEFERRED 工具及首次来源 Step。 |

## 6. 事务与并发约束

- 任务启动、恢复、续租和终结使用条件更新，不采用“先查后改”代替 CAS。
- 工具终态只能从预期状态迁移，晚到结果不能覆盖 `UNKNOWN`。
- `arguments_json` 使用 `LONGTEXT` 保存模型原文。格式错误参数必须能进入 Tool Runtime 并转换为模型可见失败，不能在数据库 JSON 校验阶段丢失。
- `agent_thread.active_task_id` 是跨 JVM 的 Active Turn 唯一槽位；创建 Turn、Task 和初始生命周期 Item 必须在持有 Thread 行锁的同一事务中完成。首条 Context/Initial Input Transcript 延迟到真实模型 Step，由 `prepareModelStep` 按 `USER` 或 `INTERNAL_CONTEXT` 来源原子写入。
- `createActiveTask` 观察到活动槽位已占用时返回明确的 `ActiveTaskConflictException`；普通 START
  失败关闭为 `ActiveTurnExistsException`，不会自动改变语义为 Steer。只有显式 Steer 携带
  `expectedTurnId` 才能向活动任务投递输入；连接、SQL 和其他约束异常不会被伪装成并发冲突。
- Task attempt 是 Transcript、Item、Step、Tool、Lease 写入的 fencing token，旧 attempt 的晚到结果不允许修改当前事实。
- `requestTaskInterruption` 按 Task→Thread 的稳定顺序加行锁，在同一事务中校验 task attempt、
  把可中断状态迁移到 `INTERRUPTING` 并追加唯一的 `TASK_CANCELLATION_REQUESTED` Item。
  相同 attempt 的并发或重复请求只返回 `ALREADY_REQUESTED`，不得产生第二条审计事实；旧
  attempt 或终态任务返回 `LOST_RACE`。Task/Thread 行锁与该跨表事务是 **Infinity 工程适配**，
  用于在多 JVM 中保留 Codex 单次接受取消和单一终态的参考语义。
- `beginTaskRecovery` 在一次事务内增加 Task attempt、迁移未完成 Step 与整批 Tool Ledger、把遗留 `RUNNING` 改为 `UNKNOWN`、推进 Turn/Thread 到 `RECOVERING`，并追加 `RECOVERY_STARTED`；不存在“Task 已接管但父聚合或审计事件仍属于旧状态”的中间事实。
- `finalizeFinalResponse` 使用 Task→Thread→Step 的稳定加锁顺序，把 FINAL_READY Step 完成、`last_completed_step`、`STEP_COMPLETED` 与成功聚合裁决放在同一事务。存在晚到 Steer 时提交 Step 进度但保持 Task/Turn/Thread 运行；没有输入时同步完成聚合并释放 `active_task_id`。
- `finalizeModelResponseFailure` 在单一事务中锁定 Task、Thread 与当前 Step，追加 `MAX_OUTPUT/FAILED` 响应中已完成的文本和 Provider State，然后同步终结 Step/Task/Turn/Thread 并释放 `active_task_id`。这个原子边界消除了“已保存失败输出，但任务仍可恢复重采样”的崩溃窗口。
- Steer 入队与最终响应收口使用相同 Task→Thread 加锁顺序，因此数据库中只会出现“Steer 先提交并继续同一 Turn”或“Turn 先完成并拒绝 Steer”两种完整顺序。
- Store 公开端口只保留带 attempt fencing 的单聚合 CAS 和跨表原子命令；测试不得通过无 fencing 的逐表写入拼装生产状态。
- Steer 输入通过 `PENDING → CLAIMED → APPLIED` 保留处理事实；认领、按 `input_kind` 写
  `USER/INTERNAL_CONTEXT` Transcript 与 `STEER_MESSAGE/INTERNAL_CONTEXT_ADDED` Item、确认应用
  在同一事务完成。
- Step 世界状态快照首次写入后不可变；相同快照可幂等重放，不同内容或关联必须失败。
- Task 创建不读取世界状态；只有 `agent_step.workspace_revision` 与其 `agent_context_snapshot` 是模型实际采样使用的动态环境事实。
- 所有时间使用 UTC `Instant`。
- App Server 使用的 Thread、Turn 与最近 Item 查询始终带显式数量上限；Thread 列表在 SQL
  层按 `tenant_id` 过滤，不能先读取其他租户数据再在应用层裁剪。
- Goal 创建、模型状态更新、控制面部分更新、使用量记账和清除采用 `Thread → Goal` 锁顺序；事件追加、Thread
  Rollout head 与 `agent_thread_goal` 投影必须在同一事务提交。
- Goal 状态更新与清除使用 `goalId + revision` fencing；完成 Goal 替换后，旧 goalId 的晚到
  写入不能影响新 Goal。
- 控制面部分更新只作用于已有 Goal，至少包含 `objective`、`status`、`tokenBudget` 之一；
  省略字段保持不变。成功更新保持 goalId、累计用量和 createdAt，并把 revision 推进一。
  无 Goal 时返回 NOT_FOUND，不能从数据库适配层隐式创建目标；创建必须使用明确的创建入口。
- `goal.control_plane_updated` canonical 载荷保存每个可选字段的存在标记、规范化请求值和完整
  结果快照；稳定事件键由旧 goalId/revision 与 Patch 内容生成。相同请求重试返回首次结果，
  旧 revision 或不同 Patch 不能覆盖当前投影。
- Goal usage 使用调用方提供的稳定 `eventId` 幂等，只允许当前 `ACTIVE` 或
  `BUDGET_LIMITED` Goal 接受新记账。`PAUSED`、`BLOCKED`、`USAGE_LIMITED`、`COMPLETE`
  以及旧 goalId 都返回冲突，避免任务停止后继续推进 revision 或预算。
- Turn Error 使用由 Turn 和稳定错误原因生成的 `eventId`，只按采样时 `goalId` 停止同一 Goal；
  BLOCKED 只覆盖 ACTIVE，USAGE_LIMITED 可覆盖 ACTIVE/BUDGET_LIMITED，已替换 Goal 不受影响。
- `listContinuableGoals()` 只返回 ACTIVE Goal，供应用 ready 后的 Continuation Coordinator
  再结合活动 Task、租约、预算和权限裁决恢复；Store 不读取 objective 做关键词意图识别。
- Plan 更新采用 `Task → Thread → Plan` 锁顺序，并校验持久化 Task 的 Thread、Turn 和当前
  attempt。Plan header、全部 items、canonical 事件与 Thread head 同事务提交。
- Plan 是进度沟通快照，不是 Task 完成条件；`agent_task_plan` 全部 COMPLETED 不会修改
  Task、Turn 或 Thread 状态。
- Goal/Plan 写入只支持 `EVENT_LOG` Thread。Legacy Thread 因不存在可重放统一事实顺序而
  失败关闭，不能只写查询投影后宣称具备恢复能力。
- 公共 `RolloutStore.append` 在开启事务前执行 schema、记录类型和单条一 MiB UTF-8 载荷预算
  准入；共享 `MySqlRolloutAppender` 在真正插入前重复执行相同策略，防止其他聚合事务绕过。
  该预算是 **Infinity 工程适配**，不是 Codex 公开常量。
- Rollout 分页在一个数据库事务中以共享行锁捕获 Thread head，再只查询
  `afterExclusive < thread_sequence <= capturedHead`；返回记录和 `hasMore` 均不得观察 head
  之后的并发追加。共享锁只保持到页面查询结束，是 MySQL 的 **Infinity 工程适配**。
- Thread Rollback 先持有 Thread 行锁，再识别 eventId 幂等重试和校验 expected head；请求
  的可见用户轮次数不足时失败关闭。Rollback Marker、Transcript 可见性、客户端安全 Item
  与 Outbox 共用一个事务，SSE 只能在提交后观察 `HISTORY_ROLLED_BACK`。Item 载荷只包含
  回滚数量、marker sequence 和 history revision，不记录 Prompt、Transcript 或 reasonCode。
  普通 Appender 入口拒绝 marker，只有 `MySqlThreadRollbackStore` 能调用内部专用入口，避免
  只写 marker 却漏写其余事务投影。

## 7. 数据库迁移

- `V1__create_agent_core.sql`：Thread、Turn 和 Item 基础结构；
- `V2__create_runtime_harness.sql`：Task、Step、Transcript、Tool Ledger 和 Input Queue；
- `V3__bind_thread_workspace.sql`：Thread 工作区逻辑绑定；
- `V4__create_context_snapshots.sql`：Step 世界状态快照和有序分区。
- `V5__harden_runtime_durability.sql`：Active Turn 槽位、Task attempt fencing 与持久化 Steer 收件箱；历史重复活动任务会使迁移直接失败。收件箱历史回填完成后才把 Turn/Task 关联收紧为非空外键，避免出现只完成一半的迁移契约。
- `V6__persist_model_provider_state.sql`：为 Transcript 增加 Provider State 的供应商、线协议、状态类型与可回放标记，用于按原始顺序恢复 Responses reasoning item 和 Chat `reasoning_content`。
- `V7__persist_task_model_snapshot.sql`：在 Task 中保存协议、四个能力位、协议 Profile 与 Provider Route 指纹；不保存 API Key。V7 前任务因无法反推原始契约而标记 `LEGACY_UNAVAILABLE`，恢复时 fail-closed。
- `V8__persist_task_base_instructions.sql`：在 Task 快照中以 `LONGTEXT` 保存创建时冻结的可信基础指令。V8 前任务没有该事实，迁移统一标记 `LEGACY_UNAVAILABLE`；禁止用当前配置回填后继续旧任务。
- `V19__add_thread_tenant.sql`：为 Thread 增加稳定租户归属；历史数据明确归入默认租户。
- `V20__create_subagent_collaboration.sql`：创建根树计数、Subagent、执行许可和 Mailbox 表。
- `V21__create_production_governance.sql`：创建租户配额、幂等用量、Eval、发布和治理审计表。
- `V9__remove_task_initial_workspace_revision.sql`：删除 Task 创建阶段预捕获但未参与采样或恢复裁决的重复工作区修订；历史 V2 保持不变。
- `V10__harden_tool_observation_batches.sql`：收紧 Tool Observation 批次的唯一性与恢复约束。
- `V11__create_canonical_rollout.sql`：增加 canonical Rollout、Replay checkpoint、历史修订和
  客户端事件 Outbox；历史 Thread 明确保留为 `LEGACY_PROJECTION`。
- `V12__create_tool_approval.sql`：增加 Tool Approval 请求、决定、权限事实和幂等键投影。
- `V13__create_goal_and_plan_projections.sql`：增加 Thread 当前 Goal、Task 当前 Plan header 和
  有序 Plan items，并通过 `(thread_id, last_rollout_sequence)` 外键关联 canonical 事实。
- `V14__classify_turn_input_source.sql`：为 Turn 增加 `input_kind`，区分真实用户轮次与 Goal
  continuation 等内部上下文轮次；历史数据按 `USER` 保持兼容。
- `V15__classify_queued_input_source.sql`：为持久化输入队列增加 `input_kind`，确保内部 Goal
  Steer 恢复后不会被错误重放为用户消息。
- `V16__create_context_compaction.sql`：保存 Replacement History 安装事实和可见历史投影边界。
- `V17__create_agent_memory.sql`：增加两阶段候选、全局整合租约、摘要、记忆文档和来源引用。
- `V18__create_tool_activation.sql`：增加 Thread 延迟工具激活和首次来源 Step，保证恢复原
  `tool_search` Step 时可以排除下一 Step 才生效的目录变化。


世界状态只在真实 Step 开始后捕获，并在模型请求发出前与 Step 一起写入；最近已完成步骤查询用于下一 Step 的差异注入。恢复未完成 Step 时以该 Step 已持久化的哈希、Workspace 修订和工具目录校验当前环境，不能回退到 Task 创建时的旧观察。分区正文使用 `LONGTEXT` 保真，Section ID 与顺序通过唯一键和主键约束。

## 8. 构建与测试

本模块只包含以 `*IT` 命名的真实 MySQL 集成测试，因此 Surefire 明确豁免无单元测试，Failsafe 则要求发现集成测试。测试类路径使用 Logback 承接 `InfinityLogger`，避免测试在无日志后端时静默运行。默认构建会编译并发现该测试；只有显式设置环境变量后才启动 MySQL Testcontainers：

集成测试通过生产 `createActiveTask` 事务入口创建 Active Turn，并验证包含可信基础指令且无 Provider 凭证的模型快照按原文往返、两个数据库线程同时竞争时只有一个 Turn/Task 提交、失败方收到显式活动槽位裁决并能条件投递一次 Steer，以及第二 Lease Owner 不能取得执行权；中断场景让两个真实数据库线程同时调用 `requestTaskInterruption`，验证一次 `REQUESTED`、一次 `ALREADY_REQUESTED`、重复调用幂等、审计 Item 唯一以及旧 attempt 被 fencing；恢复场景直接调用 `beginTaskRecovery`，证明该事务自身完成 `RUNNING → UNKNOWN`、attempt 接管、父聚合推进和恢复事件追加，不允许测试预先手工改写工具状态；最终响应场景让两个真实数据库线程竞争 Steer 与 `finalizeFinalResponse`，并验证 FINAL_READY Step 始终与任务进度一起提交、旧 attempt 无法收口。通用失败和中断终态仍通过 `finalizeTask` 收口。测试不得通过分别插入 Turn 与 Task 人为制造多个非终态任务，否则会绕开本模块需要证明的数据库不变量。

非正常模型响应场景在执行 `finalizeModelResponseFailure` 后立即模拟进程退出，不再调用其他 Harness 收口。测试验证安全输出与整个失败聚合同时提交、工具调用不落盘、恢复扫描不会再次采样，以及旧 attempt 重复收口返回 `LOST_RACE`。

Stage 7 MySQL 测试还应覆盖：未完成 Goal 创建冲突、COMPLETE 替换、旧 goalId/revision
写入拒绝、控制面正文/状态/预算组合更新、空 Goal 不隐式创建、控制面更新稳定事件幂等、
usage eventId 幂等、并发使用量无丢失、非活动 Goal 晚到 usage 拒绝、预算边界、ACTIVE Goal
恢复查询、Plan 首次创建竞争、Plan revision 冲突、完整 items 替换，以及在任一投影 SQL
失败时 canonical Rollout 与 Thread head 同步回滚。

Stage 6 回滚集成测试应在真实 MySQL 中验证：marker、Transcript 可见性、
`HISTORY_ROLLED_BACK` Item 与 Outbox 原子提交；任一投影写入失败时整体回滚；相同 eventId
并发重试只产生一组事实；回滚轮次数超过可见历史时不写入任何 marker 或投影。

`MySqlRolloutStoreIT` 还会人为构造一条超过 Thread head 的尾记录，验证分页结果不会超过
captured head、`hasMore` 与该 head 一致，并验证公共 Store 直接追加 Rollback Marker 在写库前
失败关闭。该测试需要显式启用真实 MySQL Testcontainers，本轮没有将未运行测试描述为通过。

恢复事务提交后记录安全结构化事件 `infinity.agent.store.recovery_claimed`。事件只包含可关联的
Thread、Turn、Task 和新 attempt，不记录 Prompt、工具参数、工具输出或供应商载荷。

Goal/Plan 事务返回后记录：

```text
infinity.agent.goal.created
infinity.agent.goal.status_updated
infinity.agent.goal.control_plane_updated
infinity.agent.goal.usage_recorded
infinity.agent.goal.turn_error_stopped
infinity.agent.goal.cleared
infinity.agent.goal.write_conflict
infinity.agent.plan.updated
infinity.agent.plan.write_conflict
```

这些事件只携带关联 ID、revision、状态、Plan item 数量和 Token/time 数值，不记录 Goal
objective、Plan step/explanation、Prompt 或 canonical payload 正文。

```bash
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

Windows PowerShell：

```powershell
$env:RUN_MYSQL_TESTS='true'
.\mvnw.cmd -B -ntp -pl store-mysql -am verify
```

静态 Migration 文本检查、测试源码编译和被跳过的 Testcontainers 测试均不能描述为“真实 MySQL 验收通过”。
