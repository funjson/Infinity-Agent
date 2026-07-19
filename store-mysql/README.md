# store-mysql

## 1. 模块职责

该模块使用 MySQL InnoDB、Spring JDBC 和事务模板实现 `AgentStateStore`，为 Runtime 提供持久化状态、条件更新、任务 Lease、工具账本和输入队列。

## 2. 架构位置

```text
agent-runtime
     │ AgentStateStore
     ▼
MySqlAgentStateStore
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
    └── MySqlAgentStateStore
```

## 4. 核心类

| 类 | 职责 |
|---|---|
| `MySqlStoreConfiguration` | 通过 Spring JDBC 和事务管理器注册 MySQL 状态存储 Bean。 |
| `MySqlAgentStateStore` | 实现 Thread、Turn、Task、Step、Transcript、Item、ToolExecution、Lease 和 QueuedInput 的全部读写及 CAS。 |

## 5. 数据表

| 表 | 作用 |
|---|---|
| `agent_thread` | 会话、当前模型配置、逻辑工作区、相对工作目录与唯一 `active_task_id`。 |
| `agent_turn` | 用户轮次。 |
| `agent_item` | 面向客户端和审计的追加事件。 |
| `agent_task` | 任务状态、Lease、attempt、进度和无凭证模型执行契约；不保存动态工作区修订。 |
| `agent_step` | 每次模型采样的快照、实际 Workspace 修订和状态。 |
| `agent_transcript` | Provider 无关的模型历史，并以 `task_attempt` 隔离晚到写入。 |
| `agent_tool_execution` | 工具派发边界、Task attempt、工具重试 attempt、参数原文、幂等性和终态。 |
| `agent_input_queue` | 绑定目标 Task attempt 的持久化 Steer 收件箱及处理状态。 |
| `agent_context_snapshot` | 每个 Step 实际使用的世界状态版本和整体指纹。 |
| `agent_context_section` | 世界状态分区顺序、比较状态、模型文本和分区指纹。 |

## 6. 事务与并发约束

- 任务启动、恢复、续租和终结使用条件更新，不采用“先查后改”代替 CAS。
- 工具终态只能从预期状态迁移，晚到结果不能覆盖 `UNKNOWN`。
- `arguments_json` 使用 `LONGTEXT` 保存模型原文。格式错误参数必须能进入 Tool Runtime 并转换为模型可见失败，不能在数据库 JSON 校验阶段丢失。
- `agent_thread.active_task_id` 是跨 JVM 的 Active Turn 唯一槽位；创建 Turn、Task 和初始生命周期 Item 必须在持有 Thread 行锁的同一事务中完成。首条 Context/User Transcript 延迟到真实模型 Step，由 `prepareModelStep` 按顺序原子写入。
- `createActiveTask` 观察到活动槽位已占用时返回明确的 `ActiveTaskConflictException`，供 Submission Loop 重读并尝试一次 Steer；连接、SQL 和其他约束异常不会被伪装成并发冲突。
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
- Steer 输入通过 `PENDING → CLAIMED → APPLIED` 保留处理事实；认领、写 Transcript/Item 和确认应用在同一事务完成。
- Step 世界状态快照首次写入后不可变；相同快照可幂等重放，不同内容或关联必须失败。
- Task 创建不读取世界状态；只有 `agent_step.workspace_revision` 与其 `agent_context_snapshot` 是模型实际采样使用的动态环境事实。
- 所有时间使用 UTC `Instant`。

## 7. 数据库迁移

- `V1__create_agent_core.sql`：Thread、Turn 和 Item 基础结构；
- `V2__create_runtime_harness.sql`：Task、Step、Transcript、Tool Ledger 和 Input Queue；
- `V3__bind_thread_workspace.sql`：Thread 工作区逻辑绑定；
- `V4__create_context_snapshots.sql`：Step 世界状态快照和有序分区。
- `V5__harden_runtime_durability.sql`：Active Turn 槽位、Task attempt fencing 与持久化 Steer 收件箱；历史重复活动任务会使迁移直接失败。收件箱历史回填完成后才把 Turn/Task 关联收紧为非空外键，避免出现只完成一半的迁移契约。
- `V6__persist_model_provider_state.sql`：为 Transcript 增加 Provider State 的供应商、线协议、状态类型与可回放标记，用于按原始顺序恢复 Responses reasoning item 和 Chat `reasoning_content`。
- `V7__persist_task_model_snapshot.sql`：在 Task 中保存协议、四个能力位、协议 Profile 与 Provider Route 指纹；不保存 API Key。V7 前任务因无法反推原始契约而标记 `LEGACY_UNAVAILABLE`，恢复时 fail-closed。
- `V8__persist_task_base_instructions.sql`：在 Task 快照中以 `LONGTEXT` 保存创建时冻结的可信基础指令。V8 前任务没有该事实，迁移统一标记 `LEGACY_UNAVAILABLE`；禁止用当前配置回填后继续旧任务。
- `V9__remove_task_initial_workspace_revision.sql`：删除 Task 创建阶段预捕获但未参与采样或恢复裁决的重复工作区修订；历史 V2 保持不变。


世界状态只在真实 Step 开始后捕获，并在模型请求发出前与 Step 一起写入；最近已完成步骤查询用于下一 Step 的差异注入。恢复未完成 Step 时以该 Step 已持久化的哈希、Workspace 修订和工具目录校验当前环境，不能回退到 Task 创建时的旧观察。分区正文使用 `LONGTEXT` 保真，Section ID 与顺序通过唯一键和主键约束。

## 8. 构建与测试

本模块只包含以 `*IT` 命名的真实 MySQL 集成测试，因此 Surefire 明确豁免无单元测试，Failsafe 则要求发现集成测试。测试类路径使用 Logback 承接 `InfinityLogger`，避免测试在无日志后端时静默运行。默认构建会编译并发现该测试；只有显式设置环境变量后才启动 MySQL Testcontainers：

集成测试通过生产 `createActiveTask` 事务入口创建 Active Turn，并验证包含可信基础指令且无 Provider 凭证的模型快照按原文往返、两个数据库线程同时竞争时只有一个 Turn/Task 提交、失败方收到显式活动槽位裁决并能条件投递一次 Steer，以及第二 Lease Owner 不能取得执行权；中断场景让两个真实数据库线程同时调用 `requestTaskInterruption`，验证一次 `REQUESTED`、一次 `ALREADY_REQUESTED`、重复调用幂等、审计 Item 唯一以及旧 attempt 被 fencing；恢复场景直接调用 `beginTaskRecovery`，证明该事务自身完成 `RUNNING → UNKNOWN`、attempt 接管、父聚合推进和恢复事件追加，不允许测试预先手工改写工具状态；最终响应场景让两个真实数据库线程竞争 Steer 与 `finalizeFinalResponse`，并验证 FINAL_READY Step 始终与任务进度一起提交、旧 attempt 无法收口。通用失败和中断终态仍通过 `finalizeTask` 收口。测试不得通过分别插入 Turn 与 Task 人为制造多个非终态任务，否则会绕开本模块需要证明的数据库不变量。

非正常模型响应场景在执行 `finalizeModelResponseFailure` 后立即模拟进程退出，不再调用其他 Harness 收口。测试验证安全输出与整个失败聚合同时提交、工具调用不落盘、恢复扫描不会再次采样，以及旧 attempt 重复收口返回 `LOST_RACE`。

恢复事务提交后记录安全结构化事件 `infinity.agent.store.recovery_claimed`。事件只包含可关联的
Thread、Turn、Task 和新 attempt，不记录 Prompt、工具参数、工具输出或供应商载荷。

```bash
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

Windows PowerShell：

```powershell
$env:RUN_MYSQL_TESTS='true'
.\mvnw.cmd -B -ntp -pl store-mysql -am verify
```

静态 Migration 文本检查、测试源码编译和被跳过的 Testcontainers 测试均不能描述为“真实 MySQL 验收通过”。
