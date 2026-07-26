# 阶段 6：Codex Rollout、Replay 与恢复对齐说明

## 1. 文档目的

本文说明 Infinity Agent 阶段 6 的 canonical Rollout、Replay、Thread Rollback 和 Outbox/SSE
与 Codex 公开实现之间的映射与差异。

Codex 源码基线固定为：

```text
openai/codex
commit: 21db216db05d13713f09189fc44872d22cf47fc4
```

本文只描述该提交能够证明的 Codex 语义。MySQL、事务 Outbox、HTTP SSE、对象存储和多 JVM
租约属于 **Infinity 工程适配**，不得描述成 Codex 原生同名实现。

## 2. Codex 参考语义

| Codex 源码位置 | 可确认的职责 |
|---|---|
| `codex-rs/protocol/src/protocol.rs` 的 `RolloutItem` | canonical 流包含 `SessionMeta`、模型响应项、Turn Context、Compacted、World State 和事件消息等不同事实。 |
| `codex-rs/rollout/src/recorder.rs` | `RolloutRecorder` 按接收顺序追加 canonical items；后台 writer 保留未写后缀，并提供 `persist`、`flush`、`shutdown` 屏障和恢复重试。 |
| `codex-rs/thread-store/src/local/live_writer.rs` | canonical JSONL 先持久化，再物化到 SQLite 查询投影；SQLite 可以落后或重建，不能领先 canonical history。 |
| `codex-rs/core/src/session/rollout_reconstruction.rs` | Resume 时按 Rollout 重建 History、Turn Context、Compaction replacement history 和 World State；回滚标记使最新用户轮次从有效历史中消失。 |
| `codex-rs/core/src/session/handlers.rs` 的 `thread_rollback` | 活动 Turn 期间拒绝回滚；回滚前 flush 历史，追加 `ThreadRolledBack` 标记，重建上下文并持久化标记。 |
| `codex-rs/core/src/thread_rollout_truncation.rs` | 回滚标记按用户轮次边界影响有效历史；原始 Rollout 流仍保留标记之前的记录。 |
| `codex-rs/core/src/agent/control/spawn.rs` | Resume/Fork 在快照父历史前确保 Rollout 已物化并 flush，再按选择的历史边界生成新会话历史。 |

Codex 本地 canonical JSONL 与可重建 SQLite 投影的持久化顺序，不等同于 Infinity 使用 MySQL
事务同时提交 canonical 行和查询投影。两者共享的核心语义是：canonical 顺序事实优先，投影不能
成为更早或相互矛盾的事实来源。

## 3. 概念映射

| Codex 概念 | Infinity Agent 实现 | 映射说明 |
|---|---|---|
| `RolloutItem` | `RolloutRecordType` + `RolloutPayload` | 使用稳定 envelope、schemaVersion 和 payloadVersion 表达不同事实。 |
| `RolloutRecorder` | `RolloutStore`、`MySqlRolloutAppender` | 按 Thread 分配严格连续 sequence，并用 eventId 保证幂等。MySQL 行锁是工程适配。 |
| Rollout JSONL | `agent_rollout_record` | MySQL canonical 表是 **Infinity 工程适配**。 |
| `SessionMeta` 首项 | `SESSION_META` 第一条约束 | 新 Event Log Thread 的 sequence 1 必须是 Session Meta。 |
| Rollout reconstruction | `RolloutReplayer`、`ReplayState` | 使用无副作用纯函数检查并重放 canonical 记录。 |
| Resume 的 replacement history | `ReplayCheckpoint` + tail | 当前检查点只作为可验证性能优化；阶段 8 才实现上下文压缩算法。 |
| `ThreadRolledBack` | `ROLLBACK_MARKER`、`RollbackMarkerPayload` | 按用户轮次隐藏有效历史，保留原始审计记录。 |
| App Server 事件通知 | `AgentItem` + Outbox + HTTP SSE | MySQL Outbox、Last-Event-ID 和 HTTP SSE 是 **Infinity 工程适配**。 |

## 4. Canonical Rollout 与查询投影

阶段 6 将三类数据严格区分：

```text
canonical Rollout
    └── 恢复和审计的顺序事实来源

Runtime / Transcript / Agent Item projection
    └── 领域状态、模型上下文和客户端查询视图

Outbox
    └── 指向已经脱敏 Agent Item 的至少一次通知任务
```

对使用 `EVENT_LOG` 模式的新 Thread，`MySqlAgentStateStore` 在同一数据库事务中先追加 Rollout
记录，再写 Transcript/Item/Runtime 投影。若事务回滚，以上内容全部回滚；客户端不能观察到只有
一半的事实。

旧 Thread 没有统一的历史顺序，保留为 `LEGACY_PROJECTION`。系统不得把旧的 `agent_item` 与
`agent_transcript` 人工拼接后冒充 canonical Rollout。

## 5. 追加与幂等不变量

每个 Rollout Record 保存：

- Thread 内严格连续的 `threadSequence`；
- 跨 HTTP/任务重试稳定的 `eventId`；
- Turn、Task、Step、Tool Execution 和原始 Task Attempt 关联；
- `recordType`、`schemaVersion`、`payloadType`、`payloadVersion`；
- 稳定载荷或 Rollback Marker；
- 创建时间。

追加流程：

```text
Store 与共享 Appender 校验 schema、记录类型和 UTF-8 载荷预算
        ↓
锁定 agent_thread Rollout head
        ↓
校验 rollout_mode 与 expectedHeadSequence
        ↓
分配连续 sequence 并插入全部 Record
        ↓
CAS 推进 head 和 historyRevision
        ↓
同事务写领域/查询/Outbox 投影
```

相同 eventId 的完全相同批次可以返回既有记录；相同 eventId 不同 canonical 内容必须失败关闭。
Task Attempt 接管不能改写记录中的 `originTaskAttempt`，也不能让旧执行者覆盖新终态。

Codex 公开 `RolloutRecorder` 接受已经形成的协议项并追加到本地 canonical 文件；Infinity 的
MySQL 事务需要额外限制单条记录大小，因此第一版在 Store 和共享 Appender 双边界执行一 MiB
UTF-8 载荷预算。该值与类型允许列表是 **Infinity 工程适配**，不能描述成 Codex 常量。

`readAfter` 在同一数据库事务中以共享行锁捕获 Thread head，并用
`afterExclusive < thread_sequence <= capturedHead` 读取页面。这个显式上界保证并发追加不会
改变已经返回页面的边界，`hasMore` 也只相对 captured head 解释。共享锁和分页 SQL 都是
**Infinity 工程适配**。

## 6. Replay 与检查点

`RolloutReplayer` 只执行确定性状态归约：

```text
空 ReplayState，或已校验 ReplayCheckpoint
        ↓
按 sequence 应用连续 tail
        ↓
校验 Thread、sequence、schemaVersion 和回滚修订
        ↓
生成 ReplayState 与 projectionHash
```

Replay 期间禁止：

- 调用模型；
- 执行工具或恢复外部副作用；
- 访问网络；
- 发布 SSE；
- 修改 canonical Record。

检查点只优化读取。删除全部检查点后从 sequence 1 完整重放，必须得到与“检查点 + tail”相同的
`projectionHash`。未知 schemaVersion、sequence 缺口、跨 Thread Record、检查点摘要不一致和非法
回滚修订均失败关闭。

当前 `ReplayCheckpoint` 与 Store 已经存在，但“应用启动时从检查点自动恢复全部 Runtime 聚合并继续
未完成 Task”的端到端编排仍需要进程强杀矩阵验证，不能仅以 Replay 单元测试代替。

## 7. Tool Observation 原子提交

模型工具批次只有在以下事实一起提交后才能进入下一 Step：

```text
按模型顺序排列的 TOOL_RESULT Transcript
        +
对应 Step COMPLETED
        +
canonical Rollout 记录
        +
客户端安全 Item / Outbox（若产生）
```

`ToolObservationBatch` 使用 Task Attempt、Step 和 Call ID 围栏。崩溃后重放完全相同的批次应返回
既有事实；不同内容使用相同 Call ID/Step 必须失败关闭。这样可以防止“模型已经看到工具结果，但
Step 仍显示未完成”或相反的双写状态。

## 8. Thread Rollback

Rollback 不是删除历史，也不是撤销工具副作用：

```text
确认没有活动 Turn
        ↓
锁定 Thread 并校验 expected Rollout head
        ↓
识别最新 N 个仍可见 USER Turn
        ↓
追加 ROLLBACK_MARKER，historyRevision + 1
        ↓
隐藏对应 Transcript 查询投影
        ↓
追加 HISTORY_ROLLED_BACK Agent Item 和 Outbox
        ↓
同一事务提交后返回
```

Rollback Marker、Transcript 可见性、客户端安全 Item 与 Outbox 必须全部成功或全部回滚。Item 只
包含回滚数量、marker sequence 和 history revision，不复制 Prompt、Transcript 或原因正文。

公共 `RolloutStore.append` 和普通 MySQL Appender 明确拒绝 `ROLLBACK_MARKER`。只有
`MySqlThreadRollbackStore` 可以调用包内专用 marker 入口，确保任何 marker 都与 Transcript
可见性、客户端 Item 和 Outbox 位于同一个事务；不能把结构合法的 marker 当作普通事实绕过。

原始 Rollout 和审计记录永久保留。回滚不会撤销已经修改的文件、启动的命令、网络请求、消息发送
或其他外部系统写入。调用方必须单独处理这些副作用。

Codex 本地实现通过 flush、应用 reconstruction、追加 marker 和继续重试持久化来保持本地会话；
Infinity 使用 MySQL 行锁、expected head 和同步事务响应，是多 JVM 部署的 **Infinity 工程适配**。

## 9. Outbox 与 SSE

`DurableEventStreamService` 只发送已经脱敏的持久化 `AgentItem`：

```text
客户端连接携带 Last-Event-ID
        ↓
按 Item sequence 回放游标之后的记录
        ↓
OutboxDeliveryMonitor 至少一次发出本 JVM 唤醒通知
        ↓
连接从数据库继续读取，而不是相信通知正文
```

Outbox 通知可以重复或丢失；SSE 的事实来源仍是数据库 Item 游标。本地通知只降低延迟，跨 JVM
通知丢失会由定时轮询补齐。canonical Rollout、Transcript 原文和模型 delta 不直接进入 SSE。

Codex App Server 使用自身事件协议；HTTP SSE、MySQL Outbox、认领超时和 Last-Event-ID 是
**Infinity 工程适配**。

## 10. 当前范围边界

1. 阶段 6 建立 canonical Rollout、纯 Replay、Rollback 和 Outbox/SSE 基础组件；不包含
   阶段 8 的压缩触发、摘要模型调用和 replacement history 生成算法；
2. 检查点是性能机制，不是原始事实；当前还没有完成所有 Runtime 投影的启动自动恢复场景；
3. Worker 自身重启后的 execution ledger 恢复仍受阶段 5 内存实现限制；
4. 进程强杀、MySQL 事务回滚、SSE 断线和多 JVM 认领必须在真实环境验证；
5. Rollback 只改变后续模型可见历史，不补偿任何外部副作用；
6. `LEGACY_PROJECTION` Thread 没有 canonical Rollout，不能提供等价的 Replay/Rollback 保证。

具体验收矩阵见 [S6-ACCEPTANCE.md](S6-ACCEPTANCE.md)。
