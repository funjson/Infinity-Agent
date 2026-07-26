# 阶段 6 验收标准与测试矩阵

## 1. 验收原则

阶段 6 的核心是“崩溃之后仍能从持久化事实确定地解释发生了什么”，因此只运行正常路径单元测试
不足以完成验收。必须在真实 MySQL 事务、应用进程强杀、SSE 断线、多实例认领和大输出场景中验证。

本文编写时未执行完整阶段 6 测试。下表是必须执行的验收 Case，不是已通过报告。仓库中已有类型
或测试源码只说明存在代码落点，不代表功能已经由本轮验证。

## 2. Canonical Rollout

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S6-01 | 首项约束 | 新 Event Log Thread 首次追加非 `SESSION_META` | 失败关闭，head 保持零 |
| S6-02 | 连续 sequence | 多线程/多实例并发向同一 Thread 追加 | 只允许一个 expected head 成功，sequence 无缺口、无重复 |
| S6-03 | 批次原子性 | 批次中间注入 SQL 故障 | Record、head、领域投影和 Outbox 全部回滚 |
| S6-04 | eventId 幂等 | 完全相同批次在响应丢失后重试 | 返回既有连续记录，不再次推进 head |
| S6-05 | eventId 冲突 | 相同 eventId 改变 Record 类型、载荷或关联标识 | 失败关闭并报告数据冲突 |
| S6-06 | Attempt 围栏 | 旧 Task Attempt 晚到提交 | 不能覆盖或插入为当前 Attempt 的事实 |
| S6-07 | Legacy 隔离 | 对 `LEGACY_PROJECTION` Thread 请求 canonical 保证 | 明确返回历史不可用，不拼接旧投影冒充 Rollout |
| S6-07A | 持久化准入 | 未知 schema、禁止类型或单条 UTF-8 载荷超过一 MiB | Store 与共享 Appender 均在写库前失败关闭，不能留给 Replay 拒绝 |
| S6-07B | 分页 captured head | 捕获 head 后有新尾记录可见 | 页面不返回 `sequence > capturedHead` 的记录，`hasMore` 只相对 captured head 计算 |

## 3. Replay 与检查点

| ID | Case | 期望结果 |
|---|---|---|
| S6-08 | 完整 Replay | 从 sequence 1 重放固定 Rollout | 重复执行得到相同 `projectionHash` |
| S6-09 | Checkpoint + tail | 从合法检查点重放余下记录 | 与完整 Replay 的历史、修订和摘要一致 |
| S6-10 | sequence 缺口/倒序 | 缺一条、重复或乱序记录 | 失败关闭，不返回部分 History |
| S6-11 | 跨 Thread Record | tail 中混入其他 Thread 记录 | 失败关闭 |
| S6-12 | 未知 schema | Record 使用不支持的 schemaVersion | 抛出稳定不支持异常，不跳过记录 |
| S6-13 | 损坏检查点 | Thread、projectionVersion 或 hash 不一致 | 丢弃/拒绝检查点；不能把它当成可信事实 |
| S6-14 | Replay 无副作用 | Replay 时注入模型、工具、网络和事件发布探针 | 所有副作用调用次数均为零 |

## 4. Transcript、Step 与 Tool Result 原子性

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S6-15 | Tool Observation 批次 | 提交多个按模型顺序排列的结果和 Step 完成 | 全部同事务提交，顺序稳定 |
| S6-16 | 批次故障 | 写入第 N 个 Tool Result 后故障 | 结果和 Step 完成全部回滚 |
| S6-17 | 幂等重放 | 相同 Step、Call ID 和内容再次提交 | 返回既有事实，不重复 Transcript |
| S6-18 | 冲突重放 | 相同 Step/Call ID 改变工具名、成功标记或正文 | 失败关闭 |
| S6-19 | 最终响应双写 | Final Transcript 与 Task/Turn/Thread 终态提交点故障 | 不出现“回复已保存但任务未完成”或反向状态 |

## 5. Thread Rollback

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S6-20 | 活动 Turn | Thread 有 active task 时回滚 | 拒绝，不改变 Rollout 和 Transcript 可见性 |
| S6-21 | expected head | 客户端使用旧 head 请求回滚 | 返回稳定冲突，要求刷新后重试 |
| S6-22 | 精确轮次 | 请求回滚 N 个可见 USER Turn | 只隐藏最新 N 个真实用户轮次，内部上下文不误计数 |
| S6-23 | 历史不足 | 可见用户轮次少于 N | 整体拒绝，不静默少回滚 |
| S6-24 | 回滚原子性 | marker、可见性、Item 或 Outbox 中途故障 | 全部回滚；不存在半提交回滚 |
| S6-25 | 回滚幂等 | 相同 eventId 重试 | 返回原 marker；同时校验 Item 与 Outbox 投影存在且一致 |
| S6-26 | eventId 冲突 | eventId 已绑定其他 Thread/数量/原因 | 失败关闭 |
| S6-27 | Replay 后历史 | 重放包含多个 rollback marker 的 Rollout | 得到正确可见历史和连续 historyRevision |
| S6-28 | 外部副作用 | 被回滚 Turn 已修改文件或写外部系统 | Rollout 保留审计事实；系统明确不声称副作用被撤销 |
| S6-28A | Marker 入口隔离 | 通过公共 `RolloutStore.append` 直接追加 marker | 写库前拒绝；只能由回滚 Store 的完整事务追加 |

## 6. Outbox 与 SSE 恢复

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S6-29 | Item/Outbox 同事务 | Item 写入后、Outbox 写入前故障 | 两者都不提交 |
| S6-30 | Last-Event-ID | 客户端收到 sequence K 后断线重连 | 只补发 K 之后的持久化 Item，无终态丢失 |
| S6-31 | 重复 Outbox 通知 | 同一事件投递两次 | 数据库游标去重语义稳定，客户端不丢后续事件 |
| S6-32 | Outbox Claim 超时 | 分发节点认领后崩溃 | 其他节点在超时后重新认领并唤醒连接 |
| S6-33 | 提交后未通知 | 数据库事务成功、进程在 signal 前崩溃 | SSE 轮询或后续认领仍能读到 Item |
| S6-34 | 慢客户端/断线 | 客户端停止读取或网络中断 | 连接资源释放；持久化游标不受影响 |
| S6-35 | 安全载荷 | 检查 SSE 与日志 | 不包含 canonical payload、Prompt、Transcript 正文、工具原始参数/输出和 Secret |

## 7. 进程强杀恢复矩阵

以下每个点应杀死 Control Plane，并在适用时分别杀死 Worker：

1. Rollout Record 写入前；
2. Record 已写但 head 尚未推进；
3. head 已推进但 Projection 尚未写；
4. Tool 已 `PLANNED` 但未派发；
5. Worker 已确认派发、Tool 为 `RUNNING`；
6. Tool 已有终态但 Observation 尚未提交；
7. Observation 已写但 Step 尚未完成；
8. Final Response 已采样但 Task 尚未收口；
9. Item/Outbox 事务已经提交但尚未 signal；
10. Rollback 事务执行中。

每个恢复结果必须属于以下可解释状态之一：

```text
未执行且可重新调度
已提交且可幂等重放
外部副作用不确定并进入 UNKNOWN/人工对账
任务明确失败或中止
```

不得出现重复非幂等副作用、sequence 缺口、终态被晚到旧执行者覆盖，或模型历史包含未提交结果。

## 8. 当前验收结论

本轮完成了阶段 6 的持久化准入、captured-head 分页和回滚入口隔离修复，但没有运行上述完整
测试。当前代码已存在 canonical Rollout、Replay、Rollback 和 Outbox/SSE 基础实现，以下事项
仍阻止阶段 6 被声明为生产验收完成：

- 全部 Runtime 聚合的 checkpoint 启动恢复尚未完成真实强杀验证；
- Worker 自身重启后的 execution ledger 仍受阶段 5 限制；
- MySQL、多 JVM Outbox、SSE 断线与 Docker 场景尚未在本轮执行。

已新增轻量 `RolloutPersistencePolicyTest` 与真实 MySQL `MySqlRolloutStoreIT` 源码，分别覆盖
S6-07A、S6-07B 和 S6-28A；只有 Maven/JUnit 与显式启用的 Testcontainers 实际运行完成后，
才能把这些 Case 标记为通过。

## 9. 建议验收命令

模块级真实 Maven 门禁：

```powershell
.\mvnw.cmd -B -ntp -T1 -pl agent-rollout,store-mysql,control-plane -am verify
```

MySQL 集成测试应使用仓库既有环境开关运行，并在结果中明确 Testcontainers/Docker 是否实际启动。
完整项目仍以 `AGENTS.md` 指定的真实 `clean verify` 脚本为准。本轮未运行这些命令。
