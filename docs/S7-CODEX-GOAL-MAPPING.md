# 阶段七：Codex Goal Extension 对齐说明

## 1. 文档范围与证据基线

阶段七只学习 Codex 已公开的持久化 Thread Goal 与 `update_plan` 语义，不把“长期任务”扩展成
自研的意图识别、Definition of Done 引擎、语义漂移评分或任务完成打分器。

本次对齐使用本机官方 Codex 源码固定提交：

```text
21db216db05d13713f09189fc44872d22cf47fc4
```

主要证据路径：

| 关注点 | Codex 源码 |
|---|---|
| Goal 六状态与持久化模型 | `codex-rs/state/src/model/thread_goal.rs` |
| `create_goal` / `get_goal` / `update_goal` 工具契约 | `codex-rs/ext/goal/src/spec.rs`、`tool.rs` |
| 生命周期 Hook、Tool 完成记账和 Turn 错误处理 | `codex-rs/ext/goal/src/extension.rs` |
| Idle continuation、外部更新、活动 Turn Steer | `codex-rs/ext/goal/src/runtime.rs` |
| 外部 get/set/clear 服务 | `codex-rs/ext/goal/src/api.rs` |
| Goal 使用量记账 | `codex-rs/ext/goal/src/accounting.rs`、`state/src/runtime/goals.rs` |
| Goal 内部上下文来源 | `codex-rs/ext/goal/src/steering.rs`、`core/src/context/internal_model_context.rs` |
| Idle 自动 Turn 的竞争门禁 | `codex-rs/core/src/session/inject.rs` |
| `update_plan` 参数和工具语义 | `codex-rs/protocol/src/plan_tool.rs`、`core/src/tools/handlers/plan.rs` |

以下结论只代表该固定提交能够证明的行为。源码没有证明的能力不会在 Infinity 中自行补齐。

## 2. Codex 参考语义

### 2.1 Goal 是跨 Turn 的 Thread 状态

Codex 的 `ThreadGoalStatus` 包含六种状态：

| 状态 | 语义 |
|---|---|
| `ACTIVE` | 目标仍在推进，可以在 Thread Idle 后继续创建 Turn。 |
| `PAUSED` | 用户或系统暂停目标，保留目标与用量。 |
| `BLOCKED` | 目标真正陷入无法继续的阻塞。 |
| `USAGE_LIMITED` | 上游硬使用额度使目标无法继续。 |
| `BUDGET_LIMITED` | 达到显式 Goal Token 预算。 |
| `COMPLETE` | 完整目标已经实现。 |

Goal 独立于 Turn 和 Task：一个 Turn 结束不等于 Goal 完成；`ACTIVE` Goal 可以跨多个 Turn 继续。
Goal 也不替代 Thread、Turn、Task 的执行状态机。

### 2.2 三个 Goal 工具

Codex Goal Extension 向模型提供三个工具：

- `create_goal`：仅在用户或 system/developer 指令明确要求时创建；普通任务不能自动推断为 Goal；
  `token_budget` 也只有在明确要求时才允许设置；存在未完成 Goal 时创建失败。
- `get_goal`：读取当前 Goal、状态、预算、Token/时间用量和剩余预算。
- `update_goal`：模型只能写 `COMPLETE` 或 `BLOCKED`。`BLOCKED` 需要同一阻塞条件连续三个
  Goal Turn 重复且已经无法取得有意义进展；暂停、恢复和受限状态由用户或系统控制。

这是一组模型可见工具契约，不是一个隐藏的意图分类器。Codex 的该实现没有先运行“这句话是否
应该创建 Goal”的分类模型，也没有通过 objective 关键词推断长期任务。Infinity 同样不增加该逻辑。

### 2.3 外部 get/set/clear 与运行时效果

Codex 的外部 `GoalService` 支持读取、设置和清除 Goal。外部 set 可以修改 objective、status 与
Token 预算；当 objective 更新且当前 Turn 仍活动时，Runtime 把 `objective_updated` 内部上下文
注入活动 Turn，然后仍检查 Thread Idle continuation。清除或切换到非活动状态时会清理活动记账状态。

Codex 用每 Thread 的 Goal 状态许可把“先结算在途用量—写 Goal—应用 Runtime 效果”串行化，避免
Idle continuation 在外部更新的中间窗口基于旧 Goal 启动。

### 2.4 使用量、预算边界和内部 Steer

Codex 在 Token usage、Tool finish、Turn stop/abort 等生命周期点结算 Goal 用量。达到显式 Token
预算后，`ACTIVE` 转为 `BUDGET_LIMITED`。Tool finish 观察到首次预算越界时，会用来源为 `goal` 的
`InternalContextSource` 向活动 Turn 注入预算收口提示；该提示不是用户原始发言。

Codex 的 Token 口径使用“非缓存输入 Token + 输出 Token”，并单独累计 Goal 活动墙钟时间。结算受
每 Thread 的 accounting permit 保护，避免多个 Tool finish Hook 重复收取同一段增量。

### 2.5 Idle continuation

Thread 进入 Idle 且 Goal 仍为 `ACTIVE` 时，Goal Extension 生成 continuation 内部上下文，并调用
`try_start_turn_if_idle`。该入口会拒绝以下竞争情况：

- 已有活动任务；
- 已有用户/客户端触发的新 Turn 输入；
- 当前处于 Plan mode；
- 预留 Idle Turn 期间又出现更高优先级工作。

因此 Goal continuation 不是无条件递归提交，也不能抢在新用户输入之前运行。

### 2.6 Turn 错误与硬使用额度

Codex 的 Goal Extension 在终止性 Turn 错误发生时停止自动 continuation：

- 明确的 `UsageLimitExceeded` 把活动 Goal 更新为 `USAGE_LIMITED`；
- 其他不可重试或重试耗尽的 Turn 错误把活动 Goal 更新为 `BLOCKED`，避免错误 continuation
  无限循环消耗 Token。

这一状态映射依赖明确的 Runtime 错误分类，不能把普通 429、短暂网络失败或一次工具失败都当成
硬使用额度或长期阻塞。

### 2.7 Plan 不是完成 Contract

Codex 明确把 `update_plan` 定义为 TODO/checklist 工具，而不是 Plan mode 的状态修改器。一次调用
提交当前完整步骤列表，每项状态为 `PENDING`、`IN_PROGRESS` 或 `COMPLETED`。

Plan 是进度可视化事实，不是 Task 完成 Contract：

- 所有 Plan Item 完成，不会自动结束 Task；
- Plan 为空，不代表 Task 完成；
- Goal 的 completion audit 是模型收到的运行指引，最终仍需根据真实状态和证据调用
  `update_goal(COMPLETE)`；
- Codex 该实现没有通用 DoD DSL、语义评分器或“完成度百分比”引擎。

## 3. Infinity 阶段七映射

| Codex 参考概念 | Infinity 实现 | 对齐情况 |
|---|---|---|
| Thread Goal | `agent-goal` 的 `ThreadGoal` | 保存 objective、六状态、预算、用量和时间。 |
| Goal tools | `CreateGoalTool`、`GetGoalTool`、`UpdateGoalTool` | 保持显式创建、只读查询、模型只写 COMPLETE/BLOCKED。 |
| update_plan | `UpdatePlanTool`、`PlanService`、`TaskPlan` | 保存 Task 当前完整计划快照，最多一个 IN_PROGRESS。 |
| Goal usage | `GoalUsageTrackerAdapter`、`GoalStore.addUsage` | 模型采样后按采样时 goalId 原子记账。 |
| Budget steer | `GoalUsageTrackerAdapter`、`GoalContextFragments.budgetLimited` | 预算越界后把 `INTERNAL_CONTEXT` 写入活动 Turn Inbox。 |
| Idle continuation | `GoalContinuationCoordinator` | 应用 ready 与 Task 完成后重新读取 ACTIVE Goal，通过正常 Runtime 入口启动内部 Turn。 |
| Objective steer | `GoalController`、`GoalContinuationCoordinator.objectiveUpdated` | 外部修改 objective 后，对活动 Turn 做带 expected turn/fence 的内部 Steer。 |
| Turn error hook | `TurnErrorListener`、`GoalTurnErrorListener` | 明确硬额度停止为 USAGE_LIMITED，其他终止错误停止为 BLOCKED。 |
| InternalContextSource("goal") | `TurnInputKind.INTERNAL_CONTEXT`、`TranscriptEntryType.INTERNAL_CONTEXT` | 内部控制上下文与真实用户消息分开审计。 |
| 当前 Goal 投影 | `MySqlGoalStore`、`agent_thread_goal` | MySQL 当前值投影并关联 canonical Rollout。 |
| Plan 投影 | `MySqlPlanStore`、`agent_task_plan*` | MySQL 保存 Task 当前计划投影。 |

### 3.1 主要调用流程

```text
显式创建 Goal
  -> GoalController 或 create_goal
  -> GoalService
  -> GoalStore 原子创建/替换已完成 Goal
  -> canonical Rollout + 当前投影
  -> Thread Idle 时 GoalContinuationCoordinator
  -> RunTurnCommand.internalContext
  -> 正常 AgentRuntime / Harness / Model-Tool 循环
```

```text
模型采样完成
  -> GoalUsageTrackerAdapter 读取 Step 的 goalId fence
  -> GoalStore.addUsage(eventId, goalId, tokenDelta, duration)
  -> 首次达到预算后 BUDGET_LIMITED
  -> 持久化 INTERNAL_CONTEXT Inbox
  -> RegularSessionTask 在下一个安全采样点吸收
```

```text
外部更新 ACTIVE Goal objective
  -> goalId + revision CAS
  -> canonical Rollout + 当前投影
  -> 仍指向同一 revision 时 Steer 当前活动 Turn
  -> 若活动 Turn 已结束则走 Idle continuation
```

## 4. Infinity 工程适配

以下内容用于 Java/MySQL/多实例部署，不应描述成 Codex 的同名公开类型：

1. `goalId + revision` CAS：阻止旧模型采样和旧 JVM 晚到写覆盖新 Goal。
2. MySQL 当前投影与 canonical Rollout 同事务：当前表可重建，Rollout 保存事实历史。
3. 使用稳定 `eventId` 做 usage 幂等：崩溃重试不会重复计费。
4. `TurnInputKind.INTERNAL_CONTEXT`：把 Goal continuation、预算提示和 objective 更新与用户原始输入
   分开持久化和审计；它对应 Codex 的内部上下文语义，但不是 Rust 类型的一一翻译。
5. 以确定性 messageId 写跨 JVM Inbox：防止同一预算或 objective revision 重复 Steer。
6. 外部 API 将“显式创建”和“已有 Goal 部分更新”拆为不同入口，并要求 revision fence。Codex
   App Server 的 set 还可在给出 objective 且无 Goal 时创建；Infinity 当前拆分是安全边界适配。
7. 控制面当前只支持设置正数 Token 预算，没有实现 Codex `Set(None)` 的显式清除预算语义。
8. Turn Error 使用稳定 eventId 与采样时 goalId 原子停止 Goal；同一 Goal 的 objective revision
   不阻断错误状态，新 goalId 不受旧 Turn 影响。

## 5. 不实现的自由扩展

阶段七明确不增加：

- 从普通 Prompt 自动识别是否创建 Goal；
- 用关键词、Embedding 或分类器判断“目标是否漂移”；
- 通用 Definition of Done DSL；
- 语义完成度评分、自动百分比或阈值终止；
- 把 Plan Item 全部完成当作 Task/Goal 完成；
- 根据 objective 猜测下一种工具、Skill、记忆或 RAG。

Codex continuation 模板确实要求模型在宣布完成前逐项核对真实证据，这属于 Goal 运行上下文和模型
工具契约，不等于存在一个独立的程序化 Contract/DoD 评分引擎。

## 6. 当前已知边界

1. **硬额度只识别结构化 code/type。** 普通 429 保持可重试 `RATE_LIMIT`；只有明确的
   `insufficient_quota`、`usage_limit_exceeded` 等稳定标识映射为 `USAGE_LIMIT_EXCEEDED`。
   未提供这种字段的兼容供应商不会根据错误正文猜测额度状态。
2. Turn Error Listener 从最后一个已固定 Step 读取 goalId。若 Turn 在第一个 Step 建立前失败，
   恢复补偿返回 `INDETERMINATE` 并阻止自动 continuation，不能事后选择当前 Goal；Codex 则在
   `on_turn_start` 建立 active-goal accounting 身份。把 Goal fence 提前到 Turn start 是后续应继续
   对齐的方向。
3. Infinity 当前在一次完整模型采样后结算 Token 和采样耗时；尚未完整复现 Codex 在 Token usage、
   Tool finish、Turn stop/abort 多个 Hook 上的增量结算及独立 Goal 活动墙钟口径。
4. Budget steer 在完整 sampling 记账后进入持久化 Inbox；Codex 参考实现是在 Tool finish Hook
   结算后注入。两者都在下一安全采样点生效，但触发时机并非一一相同。
5. Goal 与 Plan 的 MySQL、重启恢复、并发 CAS、Idle 竞争和 objective Steer 需要真实 Maven/MySQL
   场景测试后才能声明验收完成。

## 7. 结论

阶段七的正确目标不是发明一个“长期任务智能判断系统”，而是复现 Codex 的可解释组合：持久化
Thread Goal、显式工具契约、生命周期记账、内部上下文 Steer、Idle continuation，以及独立的
TODO/checklist Plan。任务是否完成仍由模型依据真实证据判断并显式调用 `update_goal`；Runtime 只
提供可恢复、可审计、不会与用户输入竞争的执行边界。
