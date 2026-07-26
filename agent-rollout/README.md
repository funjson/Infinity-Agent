# agent-rollout

## 1. 模块职责

该模块定义 Infinity Agent 的 canonical Rollout、严格顺序追加、纯 Replay、Replay
检查点和上下文回滚标记。模块只依赖 JDK，不依赖 Spring、MySQL、模型 SDK 或工具实现。

Codex 公开实现会把 `SessionMeta`、`TurnContext`、模型完成项、生命周期事件、压缩结果和
回滚标记追加到 Rollout，并在 resume 时顺序重建 History。Infinity 使用 Java 类型表达
相同职责，不逐类翻译 Rust 源码。

## 2. 架构位置

```text
Agent Runtime 聚合命令
        ↓
RolloutAppendBatch
        ↓
RolloutStore（本模块端口）
        ↓
MySQL 事务适配（store-mysql，已实现）

RolloutStore.readAfter / ReplayCheckpoint
        ↓
RolloutReplayer
        ↓
ReplayState
```

MySQL sequence 分配、Outbox、HTTP SSE 和多 JVM 锁属于 Infinity 工程
适配，不描述为 Codex 原生同名组件。

## 3. 包结构

```text
dev.infinityagent.rollout
├── history Thread 历史查询、按用户轮次回滚命令和稳定失败语义
├── model   Rollout envelope、稳定载荷、追加批次和分页
├── policy  持久化准入、版本和载荷预算
├── replay  纯 Replay、检查点、回滚修订和失败语义
└── store   持久化端口及并发冲突
```

## 4. 核心类型

| 类型 | 职责 |
|---|---|
| `RolloutRecordType` | 定义 SessionMeta、TurnContext、ResponseItem、Event、Compacted 和 Rollback Marker。 |
| `RolloutPayload` | 所有稳定载荷的密封父接口。 |
| `StableRolloutPayload` | 保存上层稳定编码正文及 SHA-256，基础模块不绑定 JSON。 |
| `RollbackMarkerPayload` | 使用精确 sequence 和连续 history revision 描述上下文回滚。 |
| `RolloutRecord` | 保存 Thread 内 sequence、幂等 eventId、关联标识、原始 attempt、版本和载荷。 |
| `RolloutRecordDraft` | 表示尚未由 Store 分配 sequence 的记录。 |
| `RolloutAppendBatch` | 携带 expected head 的原子追加批次。 |
| `RolloutAppendResult` | 验证 Store 返回的记录连续覆盖 head 范围。 |
| `RolloutPage` | 验证按 Thread sequence 分页读取的记录连续性。 |
| `RolloutPersistencePolicy` | 在真正写库前限制可持久化类型、envelope 版本、单条一 MiB 载荷预算，并隔离普通追加与专用回滚追加。 |
| `RolloutStore` | 定义普通事实的原子 append、以 captured head 为边界的 tail read、head 和 checkpoint 端口；不允许直接追加回滚 marker。 |
| `RolloutConcurrencyException` | 表示 expected head 已被其他提交推进。 |
| `ReplayState` | 保存当前可见历史修订与审计记录，并计算覆盖两者的稳定状态摘要。 |
| `ReplayCheckpoint` | 保存可丢弃、可重新生成的 Replay 性能检查点。 |
| `RolloutReplayer` | 从空历史或 checkpoint + tail 纯重放记录。 |
| `RolloutReplayException` | 表示 sequence、Thread、回滚或检查点完整性失败。 |
| `UnsupportedRolloutSchemaException` | 未知 envelope 版本的失败关闭异常。 |
| `ThreadHistoryService` | 对外提供 canonical 历史分页读取，不把查询投影冒充事实来源。 |
| `ThreadRollbackCommand` | 携带回滚轮次数、expected head 和稳定 eventId。 |
| `ThreadRollbackStore` | 定义回滚 marker 与模型可见历史投影必须原子提交的端口。 |
| `ThreadRollbackResult` | 返回 marker sequence、history revision 和实际回滚轮次数。 |
| `ThreadRollbackFailure` | 定义活动 Turn、旧 head 和历史不可用等稳定失败分类。 |
| `ThreadRollbackException` | 携带稳定失败分类，不复制用户正文或历史内容。 |

## 5. 核心流程

### 5.1 原子追加

```text
Runtime 校验 task attempt / aggregate version
        ↓
形成 RolloutRecordDraft 列表
        ↓
RolloutPersistencePolicy 校验 schema、类型和 UTF-8 载荷预算
        ↓
Store 锁定 Thread 并校验 expectedHeadSequence
        ↓
分配严格连续的 Thread sequence
        ↓
同事务写 Rollout、领域投影、客户端 Item 和 Outbox
        ↓
事务提交后才允许发布实时事件
```

本模块只定义该契约；事务实现必须落在 `store-mysql`。不要先调用 `RolloutStore`，再用
另一个事务更新 Runtime 状态，否则会形成双写窗口。

`strictVersionOne()` 的单条一 MiB 预算是 MySQL 事务和内存安全所需的
**Infinity 工程适配**，不是 Codex 公开常量。公共 `RolloutStore.append` 与共享 MySQL Appender
都会执行准入；未知 schema、禁止类型或超预算载荷不能等到严格 Replay 时才被发现。

MySQL 分页在同一事务中以 Thread 共享行锁捕获 head，再只读取
`afterExclusive < sequence <= capturedHead`。因此并发追加不会在页面中途推进边界，`hasMore`
只描述同一个 captured head 以内是否仍有记录。共享锁是 **Infinity 工程适配**。

### 5.2 Replay

```text
空 ReplayState 或已校验 ReplayCheckpoint
        ↓
按 Thread sequence 读取 tail
        ↓
校验 Thread、相邻 sequence 和 schemaVersion
        ↓
纯函数应用记录
        ↓
得到 ReplayState 与 projectionHash
```

Replay 禁止调用模型、执行工具、访问网络或发布实时事件。完整重放与
`checkpoint + tail` 必须得到相同 `projectionHash`。

### 5.3 Rollback

`ROLLBACK_MARKER` 只裁剪 `visibleRecords` 并增加 `historyRevision`；`auditRecords` 和
原始 Rollout 永远保留。回滚不会撤销文件修改、命令、消息发送或其他外部副作用。
下一次 Context 构建必须从全量 World State 开始。Infinity 的回滚只允许在没有活动 Task 时
执行，而 Context Diff baseline 又严格按 taskId 查询；回滚后的新 Turn 会创建新 Task，因而不会
读取被回滚 Task 的世界状态作为基线。该 task-scoped baseline 是 **Infinity 工程适配**，需要在
真实 MySQL 回滚后续跑场景中验证，不能仅凭静态代码审计宣称已经通过。

MySQL 适配必须在追加 marker 的同一事务中同步更新 Transcript 可见性，并追加一条不含
Prompt、Transcript 正文或原因正文的客户端安全 Agent Item 与 Outbox 记录。Item 和 Outbox
只是 SSE/审计查询投影；它们不能替代 marker，也不能在 marker 事务提交前独立发布。
通用 `RolloutStore.append` 必须拒绝 `ROLLBACK_MARKER`；只有 `ThreadRollbackStore` 可以通过
基础设施内部的专用 marker 入口完成上述完整事务。

## 6. 核心不变量

1. 每个 Thread 的 sequence 从一开始严格连续，第一条必须是 `SESSION_META`。
2. `eventId` 是幂等键；同 ID 不同内容属于数据损坏。
3. canonical Rollout 只追加、不覆盖；attempt 接管不能改写记录中的 `originTaskAttempt`。
4. 模型和工具 delta 不属于 `RolloutRecordType`，不能作为恢复事实。
5. 未知 `schemaVersion` 必须失败关闭，不能跳过后继续恢复。
6. Replay 是无副作用纯计算。
7. rollback marker 指向当前可见的精确 sequence，history revision 必须连续递增。
8. 检查点只是性能优化，删除检查点后必须能从 Rollout 完整恢复。
9. schema、记录类型和 UTF-8 载荷预算在持久化前校验，不能把不兼容记录留给 Replay 拒绝。
10. 分页记录不得超过页面返回的 captured head；普通 append 不得追加 rollback marker。

## 7. MySQL 集成要求

- 新增迁移，不修改 V1 至 V9。
- 新 Thread 使用 event-log 模式；旧 Thread 只能标记为 legacy projection，或导入一个明确
  标识的投影检查点，不能拼接 `agent_item` 与 `agent_transcript` 冒充原始统一顺序。
- Thread head、Rollout batch、Runtime 投影、客户端 Item 与 Outbox 必须同事务提交。
- Thread rollback 必须先锁定 Thread head，再识别 eventId 幂等重试；marker、Transcript
  可见性、`HISTORY_ROLLED_BACK` Item 和 Outbox 要么全部提交，要么全部回滚。
- Tool Result 批次与 Step 完成必须原子化，并以 `(step_id, entry_type, call_id)` 或等价键
  保证崩溃恢复不会重复写入。

## 8. 测试

模块测试覆盖 sequence 缺口、未知 schema、回滚修订、checkpoint + tail 一致性，以及持久化
策略的 schema/type/UTF-8 预算和普通/回滚入口隔离。MySQL 集成测试另验证 captured head
分页上界与公共 Store 的 marker 拒绝。模块加入
父 Reactor 后可运行：

```text
./mvnw -B -ntp -pl agent-rollout -am test
```

本模块创建阶段未执行该命令；只有真实 Maven 测试完成后才能声明功能验收通过。
