# agent-goal

## 1. 模块职责

该模块使用纯 Java 定义 Infinity Agent 的长期 Goal 与任务 Plan：

- 一个 Thread 当前最多有一个 Goal；
- Goal 跨越多个 Turn，保存目标状态、Token 预算、Token 使用量和运行时间；
- `create_goal`、`get_goal`、`update_goal` 保持 Codex 当前公开工具约束；
- 已有 Goal 的控制面更新支持可选 `objective`、`status`、`tokenBudget`，省略字段保持不变；
- `update_plan` 保存一个 Task 最近的完整计划快照；
- Goal/Plan 领域模型不依赖 Spring、MySQL、模型 SDK 或 JSON 实现；
- 工具适配只依赖 `tool-spi`，真实 JSON 编解码由基础设施层提供。

本模块不实现长期记忆、上下文压缩、语义漂移检测、Definition of Done、Task 终止判断或
Subagent 调度。这些能力不能为了“长期任务看起来更完整”被塞入 Goal/Plan。

## 2. Codex 概念映射

| Codex 公开概念 | Infinity 类型 | 说明 |
|---|---|---|
| Thread Goal | `ThreadGoal` | 目标正文、状态、预算、使用量和耗时。 |
| Goal status | `GoalStatus` | 严格保持 ACTIVE、PAUSED、BLOCKED、USAGE_LIMITED、BUDGET_LIMITED、COMPLETE。 |
| create_goal | `CreateGoalTool` | 只接受用户或系统显式请求；未完成 Goal 存在时失败。 |
| get_goal | `GetGoalTool` | 返回当前 Goal 和使用量，不存在不是异常。 |
| update_goal | `UpdateGoalTool` | 模型只能写 COMPLETE 或 BLOCKED。 |
| thread/goal/set | `UpdateGoalFromControlPlaneCommand`、`GoalStore` | 对已有 Goal 部分更新正文、公开状态和预算。 |
| Goal get/clear | `GoalService`、`GoalStore` | 控制面可以读取并清除目标。 |
| update_plan | `UpdatePlanTool` | 每次提交全部步骤，最多一个 IN_PROGRESS。 |
| Plan update event | `TaskPlan`、`PlanStore` | 保存最近完整快照；事件发布由 Runtime 集成。 |

Codex App Server 的 `thread/goal/set` 可以创建或更新持久化 Goal，并允许只提交 `status` 等
部分字段。Infinity 将“无 Goal 时创建”继续交给明确的 `create_goal` 或 POST 控制面入口，控制面
部分更新在无 Goal 时返回 NOT_FOUND；这是避免一个 Patch 同时承担创建和更新的
**Infinity 工程适配**。

公开的 Codex App Server 协议不向客户端暴露 `goalId`、`revision` 或 Plan revision。
`GoalRevisionFence`、Goal/Plan CAS 是 **Infinity 工程适配**：Java 服务采用 MySQL、多 JVM
执行和任务接管时，需要拒绝旧执行者或旧模型采样结果对新状态的晚到覆盖。它们不应被描述为
Codex 的同名公开协议字段。

## 3. 架构位置

```text
用户或系统输入
        ↓
模型依据开发者指令与 create_goal 工具描述决定是否调用
        ↓
模型看到 create_goal / get_goal / update_goal / update_plan
        ↓
ToolCallRuntime（策略、排他栅栏、Tool Ledger）
        ↓
本模块 Tool Adapter
        ↓
GoalService / PlanService
        ↓
GoalStore / PlanStore
        ↓
MySQL CAS 适配（store-mysql）
```

与 Codex 当前公开实现一致，Infinity 不增加关键词分类器或额外意图鉴权器去伪造确定性的
意图识别。“仅在显式请求时调用”是开发者指令和 create_goal 工具描述共同提供的模型
运行契约；外部 POST API 自身就是显式操作入口。Goal Service 只校验领域不变量。

## 4. 包结构

```text
dev.infinityagent.goal
├── model    Goal 状态、不可变快照与修订栅栏
├── service  Goal 命令、应用服务和稳定错误语义
├── store    Goal 持久化端口及进程内实现
├── plan     Plan 步骤、完整快照、服务和持久化端口
└── tool     tool-spi 适配、参数模型和 JSON/栅栏扩展端口
```

## 5. 核心类型

### 5.1 Goal

| 类型 | 职责 |
|---|---|
| `GoalStatus` | 定义 Codex 公开的六种 Goal 状态。 |
| `ThreadGoal` | 保存 Thread 当前 Goal 的不可变完整快照。 |
| `GoalRevisionFence` | 绑定采样时的 goalId 与 revision，阻止晚到写入。 |
| `CreateGoalCommand` | 保存创建目标所需的 Thread、objective 和可选预算。 |
| `UpdateGoalStatusCommand` | 保存状态 CAS 所需的 Goal 栅栏。 |
| `UpdateGoalFromControlPlaneCommand` | 保存已有 Goal 的可选正文、状态、预算及旧快照栅栏。 |
| `RecordGoalUsageCommand` | 保存稳定 eventId、Token 和运行时间增量。 |
| `StopGoalAfterTurnErrorCommand` | 保存稳定 Turn Error 事件、采样时 goalId 与 BLOCKED/USAGE_LIMITED 目标状态。 |
| `ClearGoalCommand` | 保存清除 Goal 所需的旧快照栅栏。 |
| `GoalService` | 编排 create/get/update/usage/clear 语义。 |
| `GoalErrorCode` | 定义可安全暴露的稳定领域错误码。 |
| `GoalOperationException` | 表示可预期的 Goal 领域拒绝。 |
| `GoalStore` | 定义 ACTIVE Goal 恢复查询、原子创建、模型状态 CAS、控制面部分更新 CAS、原子记账、Turn Error 停止和 CAS 清除。 |
| `GoalWriteStatus` | 区分 APPLIED、NOT_FOUND 和 CONFLICT。 |
| `GoalWriteResult` | 返回条件写入状态和当前快照。 |
| `InMemoryGoalStore` | 单 JVM 测试和嵌入场景实现，不用于多实例生产部署。 |

### 5.2 Plan

| 类型 | 职责 |
|---|---|
| `PlanItemStatus` | 定义 PENDING、IN_PROGRESS、COMPLETED。 |
| `PlanItem` | 保存一个计划步骤和状态。 |
| `TaskPlan` | 保存某个 Task 最近的完整计划快照。 |
| `UpdatePlanCommand` | 保存 update_plan 全量参数和关联标识。 |
| `PlanService` | 校验 Task 归属并以 revision CAS 替换完整快照。 |
| `PlanStore` | 定义按 Task 查询和完整快照替换端口。 |
| `PlanWriteStatus` | 区分 APPLIED 和 CONFLICT。 |
| `PlanWriteResult` | 返回计划条件写入结果。 |
| `PlanErrorCode` | 定义计划并发和归属错误码。 |
| `PlanOperationException` | 表示可预期的计划更新拒绝。 |
| `InMemoryPlanStore` | 单 JVM 测试和嵌入场景实现。 |

### 5.3 工具适配

| 类型 | 职责 |
|---|---|
| `CreateGoalArguments` | create_goal 的模型可见参数。 |
| `UpdateGoalArguments` | update_goal 的模型可见参数。 |
| `UpdatePlanArguments` | update_plan 的完整计划参数。 |
| `GoalToolArgumentCodec` | 隔离 Jackson 与纯 Java 领域模块。 |
| `GoalRevisionFenceResolver` | 从 Step Context 读取模型采样时 Goal 栅栏。 |
| `CreateGoalTool` | 严格解码参数并调用 Goal Service；调用时机由模型工具契约约束。 |
| `GetGoalTool` | 读取并编码当前 Goal。 |
| `UpdateGoalTool` | 使用采样栅栏把 Goal 更新为 COMPLETE 或 BLOCKED。 |
| `UpdatePlanTool` | 用完整列表替换 Task Plan。 |

## 6. Goal 核心流程

### 6.1 创建

```text
用户/系统明确要求追踪目标
        ↓
开发者指令和 create_goal 描述约束模型调用时机
        ↓
create_goal 参数严格解码
        ↓
GoalStore.createOrReplaceCompleted
        ├── 无 Goal：创建 ACTIVE Goal
        ├── 旧 Goal COMPLETE：使用新 goalId 替换
        └── 其他状态：UNFINISHED_GOAL_EXISTS
```

Token 预算只有在用户明确给出预算时才应传入。该约束同样来自工具描述，而不是 Service 对
Prompt 做关键词识别；模型不能因为上下文窗口或单次 Turn token 上限自行创建 Goal 预算。

### 6.2 模型更新

```text
模型采样前把 GoalRevisionFence 保存到 Step Context
        ↓
模型调用 update_goal(status)
        ↓
GoalRevisionFenceResolver 回取采样栅栏
        ↓
GoalService 只允许 COMPLETE / BLOCKED
        ↓
GoalStore 使用 goalId + revision CAS
        ├── 一致：写入并推进 revision
        └── 不一致：STALE_GOAL_REVISION
```

`BLOCKED` 不能仅表示任务困难、耗时、失败一次或希望用户澄清。Harness 的模型工具说明必须
保持 Codex 当前约束：同一阻塞条件至少连续三个 Goal Turn 出现，并且已经无法取得有效进展
时才能写 BLOCKED。该判断属于模型与 Harness 的运行契约，Goal Store 不通过猜测错误文本来
伪造意图识别。

### 6.3 控制面部分更新

```text
控制面先读取当前 Goal
        ↓
提交 expected goalId + revision
        +
可选 objective / status / tokenBudget
        ↓
GoalStore.updateFromControlPlane
        ├── 无 Goal：NOT_FOUND，不隐式创建
        ├── 栅栏过期：STALE_GOAL_REVISION
        └── 一致：保持 goalId/usage/createdAt，revision + 1
        ↓
MySQL 在同一事务追加 canonical Rollout 并更新当前投影
```

省略字段保持当前值；命令至少包含一个字段。当前公开资料只证明 `tokenBudget` 可以作为可选
正数设置，本模块没有自行扩展“显式 null 清除预算”语义。控制面更新可以同时修改多个字段，
但不能在无 Goal 时隐式创建目标。

控制面修改 objective 后，对 ACTIVE Goal 采用 Codex 同职责流程：携带 goalId/revision 的新
快照先以 `INTERNAL_CONTEXT` Steer 到当前活动 Turn；若 Thread 已经 Idle，则通过正常 START
入口发起 continuation。Steer 使用 expected turn fencing，异步投递前再次读取当前 Goal fence，
从而避免旧 revision 漂移到后续 Turn。

### 6.4 使用量记账

```text
模型调用或 Task 获得 Token / duration 与稳定 eventId
        ↓
携带执行时绑定的 goalId
        ↓
Store 在单事务内原子累加
        ↓
ACTIVE 且 tokensUsed >= tokenBudget
        ↓
BUDGET_LIMITED
```

使用量记账用稳定 `eventId` 实现崩溃重试幂等，并只用 `goalId` 隔离目标替换，不要求旧
revision。这是为了允许同一 Goal 的并行
模型调用安全累加，而不是让并发记账因 revision 竞争丢失。数据库实现必须使用原子 SQL 或
行锁，不能先读后在另一个事务覆盖累计值。

新 usage 事实只允许写入同一 `goalId` 且状态为 `ACTIVE` 或 `BUDGET_LIMITED` 的当前 Goal。
`PAUSED`、`BLOCKED`、`USAGE_LIMITED`、`COMPLETE` 以及已替换 Goal 都拒绝晚到记账；已经
成功提交过的相同 `eventId` 仍可返回首次结果。这保持 Codex 对 active-goal accounting 的
语义，避免任务停止后仍推进 Goal revision 或累计预算。

### 6.5 Runtime 错误到 Goal 状态

Codex 当前实现会在可明确识别的硬使用额度错误上把活动 Goal 转为 `USAGE_LIMITED`，并把其他
不可重试或重试耗尽的终止性 Turn 错误转为 `BLOCKED`，从而停止错误 continuation。Infinity
通过 `TurnErrorListener` 在 Task/Turn 错误终态已经持久化后执行同职责 Hook：

- 只有供应商结构化 `code/type` 明确表示硬额度耗尽时，模型层才生成
  `ModelErrorKind.USAGE_LIMIT_EXCEEDED`，并把 Goal 停止为 `USAGE_LIMITED`；
- 普通 429 保持 `RATE_LIMIT`，先由 Runtime 重试，重试耗尽后作为普通终止性 Turn Error 把
  Goal 停止为 `BLOCKED`；
- 取消、用户中断和 `WAITING_APPROVAL` 不经过 Turn Error Hook；
- Listener 从最后一个持久化 Step 恢复采样时 goalId，Store 以稳定 eventId 原子更新，旧 Turn
  不能覆盖已经替换的新 Goal；同一 Goal 的 objective revision 更新不会丢掉终止错误。

若 Turn 在第一个 Step 固定 Goal 身份前失败，Listener 不会根据当前 Thread Goal 猜测归属。
这与 Codex 在 `on_turn_start` 保存 active-goal accounting 身份仍有触发窗口差异，是明确的
**Infinity 工程适配**；后续若要消除该窗口，应把 Goal identity 原子纳入 Turn 启动事实，而不是
在失败后选择最新 Goal。

## 7. Plan 核心流程

```text
模型调用 update_plan
        ↓
严格解码 explanation + 完整 plan[]
        ↓
TaskPlan 校验最多一个 IN_PROGRESS
        ↓
读取 Task 当前 revision
        ↓
PlanStore CAS 替换完整快照
        ↓
发布计划更新事件（Runtime 集成）
```

update_plan 不是对单个步骤的增量 Patch。模型每次必须提交全部步骤；未出现在新数组中的旧步骤
被视为已从当前展示快照移除。计划允许为空，也允许所有步骤完成，但这两种情况都不能自动结束
Task。Task 完成事实仍由 Harness 的模型—工具循环、最终模型输出和持久化生命周期决定。

## 8. 必须保持的不变量

1. 一个 Thread 当前最多有一个 Goal。
2. 未完成 Goal 不能被 create_goal 覆盖；COMPLETE Goal 可以被新 goalId 替换。
3. 模型只能把 Goal 更新为 COMPLETE 或 BLOCKED。
4. 目标替换后，旧 goalId 的状态更新和使用量记账都必须失败。
5. 状态更新和清除必须使用 goalId + revision CAS。
6. 控制面部分更新只作用于已有 Goal；保持 goalId、累计用量和 createdAt，并把 revision 推进一。
7. 控制面更新省略字段保持不变，空 Patch 必须拒绝。
8. 使用量必须按 goalId 在单事务内原子累加，且新事实只接受 ACTIVE 或 BUDGET_LIMITED Goal。
9. Goal 达到显式 Token 预算时只从 ACTIVE 自动转为 BUDGET_LIMITED，不能覆盖 PAUSED、BLOCKED 或 COMPLETE。
10. Plan 每次保存完整快照，最多一个 IN_PROGRESS。
11. 相同 taskId 不能跨 Thread 或 Turn 覆盖计划。
12. Plan 完成不等于 Task 完成。

## 9. 工具副作用与并行语义

Goal/Plan 更新属于 Runtime 内部状态写入。`tool-spi` 已提供 `RUNTIME_STATE_WRITE`，
`CreateGoalTool`、`UpdateGoalTool` 和 `UpdatePlanTool` 均声明为
`RUNTIME_STATE_WRITE + EXCLUSIVE + NON_IDEMPOTENT`。它们必须经过 Tool Ledger 和排他栅栏；
不能错误标记为 READ_ONLY，也不能在执行结果未知时自动重放。

`get_goal` 是 `READ_ONLY + PARALLEL_SAFE + IDEMPOTENT`。

## 10. 日志与事件集成

本模块保持纯 Java，不直接依赖 `InfinityLogger`。MySQL Store 在状态事务提交后唯一记录 Goal/Plan
事实事件；Control Plane 只记录 Steer 与 continuation 编排结果，不能重复记录同一次创建、更新或
清除。当前安全结构化事件如下：

```text
infinity.agent.goal.created
infinity.agent.goal.status_updated
infinity.agent.goal.control_plane_updated
infinity.agent.goal.usage_recorded
infinity.agent.goal.turn_error_stopped
infinity.agent.goal.turn_error_skipped
infinity.agent.goal.cleared
infinity.agent.goal.write_conflict
infinity.agent.goal.objective_steered
infinity.agent.goal.objective_steer_skipped
infinity.agent.goal.objective_steer_failed
infinity.agent.goal.continuation_started
infinity.agent.goal.continuation_skipped
infinity.agent.goal.continuation_failed
infinity.agent.plan.updated
infinity.agent.plan.write_conflict
```

日志只记录 Thread、Turn、Task、Step、goalId、revision、状态、Token 数值和耗时数值。禁止
记录 objective、Plan step 正文、Prompt、工具原始 JSON 或供应商响应。

## 11. 后续集成要求

1. Step Context 在模型采样前保存 `GoalRevisionFence`；恢复时必须从 canonical Rollout 重建。
2. 使用 Jackson 3 实现 `GoalToolArgumentCodec`，严格拒绝未知字段，不记录原始参数。
3. 保持 create_goal 工具描述与开发者指令一致，不增加关键词意图分类器或模型参数自证字段。
4. 注册四个工具，并使 Goal/Plan 写工具经过 Tool Ledger、排他栅栏和异常归一化。
5. 模型调用完成后用本次执行绑定的 goalId 原子记录 Token 和时间使用量。
6. App Server/API 层把 `thread/goal/set` 可选字段映射到
   `UpdateGoalFromControlPlaneCommand`，并发布完整 Goal 变更通知；不得在无 Goal 时调用该更新入口。
7. Plan 更新发布标准 Item/Event。
8. 为上述上层事件补充 `InfinityLogger` 门面方法和模块 README 描述。
9. 应用 ready 后由 `GoalContinuationCoordinator` 调用 `listContinuableGoals()`，再结合活动
    Task、租约、预算和权限状态恢复 ACTIVE Goal；禁止扫描 objective 关键词推断是否继续。

## 12. 测试

加入父 Reactor 后运行：

```text
./mvnw -B -ntp -pl agent-goal -am test
```

MySQL 集成测试还必须覆盖：未完成 Goal 创建冲突、COMPLETE 替换、旧 goalId 晚到写入、状态
revision CAS、控制面正文/状态/预算部分更新、空 Goal 不隐式创建、控制面更新幂等、并行使用量
累计、预算边界、Plan 首次创建竞争、Plan revision 冲突和 Task 归属冲突。只有真实 Maven 与
数据库测试执行后才能声明 Stage 7 完成验收。
