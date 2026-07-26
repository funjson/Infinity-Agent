# 阶段七验收标准与测试矩阵

## 1. 验收口径

阶段七验收只覆盖 Codex Goal Extension 与 `update_plan` 的公开参考语义。验收不包含意图识别、
通用 Definition of Done、语义评分或根据 Plan 自动结束任务。

证据基线为官方 Codex 固定提交：

```text
21db216db05d13713f09189fc44872d22cf47fc4
```

本轮按用户要求没有运行完整测试。下表的“代码已实现”只表示已经能从当前源码定位到对应路径，
不表示 Maven、MySQL、并发场景或真实模型验收已经通过。

状态说明：

- `代码已实现，待运行`：实现路径存在，但本轮未执行正式测试；
- `部分实现`：核心路径存在，但与 Codex 参考生命周期仍有明确差距；
- `未实现`：当前没有对应运行时连接，不得宣称阶段能力已完成。

## 2. 功能验收矩阵

| ID | 场景 | 预期结果 | 当前实现位置 | 当前状态 |
|---|---|---|---|---|
| S7-01 | Goal 六状态 | 只允许 ACTIVE、PAUSED、BLOCKED、USAGE_LIMITED、BUDGET_LIMITED、COMPLETE | `GoalStatus`、V13 CHECK | 代码已实现，待运行 |
| S7-02 | 首次显式创建 | 无 Goal 时创建 ACTIVE Goal；保存可选正数预算 | `CreateGoalTool`、`GoalService`、`MySqlGoalStore` | 代码已实现，待运行 |
| S7-03 | 普通任务不自动创建 | 不运行意图分类，不因普通 Prompt 自动调用旁路创建 | `create_goal` 工具描述；无分类器 | 代码已实现，待真实模型验证 |
| S7-04 | 未完成 Goal 冲突 | ACTIVE/PAUSED/BLOCKED/受限 Goal 不得被新 create 覆盖 | `createOrReplaceCompleted` | 代码已实现，待运行 |
| S7-05 | COMPLETE Goal 替换 | 新 Goal 使用新 goalId，旧 goalId 晚到写失败 | `GoalStore`、`MySqlGoalStore` | 代码已实现，待并发测试 |
| S7-06 | get_goal | 返回当前 Goal、状态、预算、使用量和剩余预算；无 Goal 返回空结果 | `GetGoalTool` | 代码已实现，待运行 |
| S7-07 | 模型状态更新 | `update_goal` 只接受 COMPLETE/BLOCKED | `UpdateGoalTool`、`GoalService.updateGoalFromModel` | 代码已实现，待运行 |
| S7-08 | BLOCKED 三轮约束 | 工具描述要求相同阻塞连续三个 Goal Turn；Store 不猜测错误文本 | `UpdateGoalTool` 描述 | 代码已实现，待真实模型验证 |
| S7-09 | 控制面部分更新 | objective/status/tokenBudget 省略字段不变，空 Patch 拒绝 | `GoalController`、`UpdateGoalFromControlPlaneCommand` | 代码已实现，待 API 测试 |
| S7-10 | 控制面清除 | goalId + revision 匹配时清除；旧 fence 不得清除新 Goal | `GoalController`、`GoalService.clearGoal` | 代码已实现，待并发测试 |
| S7-11 | Goal CAS | 旧 Step、旧 JVM 或旧控制面 revision 晚到写被拒绝 | `GoalRevisionFence`、MySQL 条件写 | 代码已实现，待 MySQL 测试 |
| S7-12 | 使用量幂等 | 相同 eventId 重试不重复累计；相同 eventId 不同事实失败关闭 | `RecordGoalUsageCommand`、`MySqlGoalStore` | 代码已实现，待 MySQL 测试 |
| S7-13 | 并发使用量累计 | 同一 goalId 并发增量不因 revision 冲突丢失 | `GoalStore.addUsage`、MySQL 事务 | 代码已实现，待并发测试 |
| S7-14 | Token 预算边界 | ACTIVE 达到预算后只转为 BUDGET_LIMITED，不覆盖其他状态 | `ThreadGoal.addUsage`、`MySqlGoalStore` | 代码已实现，待边界测试 |
| S7-15 | Budget contextual steer | 首次预算越界写 INTERNAL_CONTEXT；最终响应收口前可在安全点吸收 | `GoalUsageTrackerAdapter`、Input Queue | 部分实现，待端到端测试 |
| S7-16 | Objective active steer | 外部 objective 更新后只向捕获到的活动 Turn 注入，不漂移到新 Turn | `GoalContinuationCoordinator.objectiveUpdated` | 代码已实现，待竞态测试 |
| S7-17 | Idle continuation | 只对 ACTIVE Goal 启动；已有活动 Turn 时跳过 | `GoalContinuationCoordinator`、`ActiveTurnExistsException` | 代码已实现，待竞态测试 |
| S7-18 | 用户输入优先 | continuation 与新用户 Turn 竞争时，内部工作不能越过用户工作 | Thread Active Slot、正常 `submitTurn` 条件写 | 部分实现，待跨 JVM 竞争测试 |
| S7-19 | 内部来源可审计 | continuation/budget/objective 更新不能存成真实 USER 输入 | `TurnInputKind.INTERNAL_CONTEXT`、V14、V15 | 代码已实现，待恢复测试 |
| S7-20 | update_plan 全量快照 | 每次替换完整列表，最多一个 IN_PROGRESS | `PlanService`、`TaskPlan`、`MySqlPlanStore` | 代码已实现，待运行 |
| S7-21 | Plan 不结束 Task | 空 Plan 或全部 COMPLETED 都不能直接完成 Task/Goal | Plan 与 Harness 状态机分离 | 代码已实现，待回归测试 |
| S7-22 | Goal/Plan canonical history | 当前投影与 canonical Rollout 在同事务推进 | `MySqlGoalPlanRolloutWriter`、V13 | 代码已实现，待 MySQL 测试 |
| S7-23 | 重启恢复 | 应用 ready 后扫描 ACTIVE Goal，避免重复 continuation | `listContinuableGoals`、`GoalContinuationCoordinator` | 部分实现，待进程重启测试 |
| S7-24 | 硬使用额度 | 只有结构化 usage-limit 错误把同一采样 Goal 写为 USAGE_LIMITED | `ModelErrorKind.USAGE_LIMIT_EXCEEDED`、`GoalTurnErrorListener` | 代码已实现，待协议/MySQL 测试 |
| S7-25 | 终止性 Turn 错误 | 不可重试/耗尽重试的 Turn 错误把同一采样 Goal 写为 BLOCKED并停止续跑 | `TurnErrorListener`、`GoalStore.stopAfterTurnError` | 代码已实现，待生命周期测试 |
| S7-26 | Listener 崩溃恢复 | Harness 已提交 FAILED 但 Listener 未完成时，启动扫描根据持久化 Task、ERROR Item 与 Step fence 补偿停止同一 Goal | `GoalTurnErrorListener.reconcileLatestFailedTurn`、`GoalContinuationCoordinator` | 代码已实现，待进程强杀测试 |
| S7-27 | 恢复身份不确定 | FAILED Task 缺少 ERROR Item 或 Step Goal fence 时返回 INDETERMINATE，禁止自动 continuation，不猜测当前 Goal | `GoalTurnErrorReconciliation` | 代码已实现，待恢复测试 |

## 3. 不应出现的实现

以下任一项出现都应判定阶段七设计偏离 Codex 参考语义：

1. 根据普通用户消息关键词自动创建 Goal。
2. 根据 objective 文本运行分类器决定是否 continuation。
3. Plan 全部 COMPLETED 后绕过 Harness 直接结束 Task。
4. 引入通用 DoD DSL、语义评分或“完成度达到阈值即成功”。
5. 把 Goal 内部上下文写成真实 `USER` Transcript。
6. 使用 Plan 或 Goal objective 作为文件、网络、工具或审批授权依据。
7. 旧 goalId、旧 revision 或旧 JVM 的晚到结果覆盖新 Goal。
8. 将普通 429、临时网络故障或一次工具失败直接映射为 USAGE_LIMITED/BLOCKED。

## 4. 必须执行的测试

### 4.1 纯 Java 与模块测试

```powershell
.\mvnw.cmd -B -ntp -T1 -pl agent-goal -am test
```

至少覆盖：

- 六状态模型与非法转换输入；
- create/get/update 工具契约；
- 未完成 Goal 冲突与 COMPLETE 替换；
- 旧 goalId/revision 写入拒绝；
- usage eventId 幂等；
- 预算边界；
- Plan 完整快照与单一 IN_PROGRESS；
- Plan 完成不改变 Task 状态。

### 4.2 Runtime/Control Plane 场景测试

```powershell
.\mvnw.cmd -B -ntp -T1 -pl control-plane -am test
```

至少覆盖：

- ACTIVE Goal 在 Thread Idle 后通过 `INTERNAL_CONTEXT` 启动新 Turn；
- 新用户 Turn 与 continuation 竞争时用户输入优先；
- objective 更新 Steer 精确命中旧活动 Turn，Turn 变化后拒绝漂移；
- 预算越界提示在最终响应之前被采样；
- 同一预算提示和 objective revision 重试不重复写 Inbox；
- 应用 ready 扫描与 Task completion 同时发生时不产生两个活动 Task。

### 4.3 MySQL 集成测试

```powershell
$env:RUN_MYSQL_TESTS='true'
.\mvnw.cmd -B -ntp -T1 -pl store-mysql -am verify
```

至少覆盖：

- Goal 投影、canonical Rollout 与 Outbox 的事务原子性；
- 并发 create、状态 CAS、控制面 Patch、clear；
- 并发 usage 累加与重复 eventId；
- V13/V14/V15 从空库迁移；
- 崩溃重启后 INTERNAL_CONTEXT 来源不丢失；
- 多 JVM continuation 竞争只产生一个活动 Task。

### 4.4 Turn Error 生命周期测试

S7-24、S7-25 的实现仍需执行以下场景：

- 明确硬使用额度耗尽 -> `USAGE_LIMITED`；
- 不可重试 Turn 错误 -> `BLOCKED`；
- 临时 rate limit/transport error 不提前停止 Goal；
- 状态更新、在途 usage 结算和停止 continuation 的单事务/幂等边界。
- Harness 已提交 FAILED 后进程退出，重启补偿仍能停止同一 Goal；
- 缺少 ERROR Item 或 Step Goal fence 时关闭自动 continuation，不能选择当前 Goal 代替。

## 5. 本轮验收结论

本轮没有执行完整测试，因此不能声明阶段七已经通过正式验收。当前源码已经具备 Goal/Plan、
持久化投影、预算提示、objective Steer、Idle continuation 和 Turn Error 停止路径；跨 JVM 竞争、
MySQL 事务、供应商结构化硬额度错误及真实模型行为仍需按上述矩阵执行后确认。
