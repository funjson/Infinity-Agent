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
| `agent_thread` | 会话、当前模型配置、逻辑工作区和相对工作目录。 |
| `agent_turn` | 用户轮次。 |
| `agent_item` | 面向客户端和审计的追加事件。 |
| `agent_task` | 任务状态、Lease、attempt 和进度。 |
| `agent_step` | 每次模型采样的快照和状态。 |
| `agent_transcript` | Provider 无关的模型历史。 |
| `agent_tool_execution` | 工具派发边界、参数原文、幂等性和终态。 |
| `agent_input_queue` | 当前 Turn 的 Steer 输入。 |
| `agent_context_snapshot` | 每个 Step 实际使用的世界状态版本和整体指纹。 |
| `agent_context_section` | 世界状态分区顺序、比较状态、模型文本和分区指纹。 |

## 6. 事务与并发约束

- 任务启动、恢复、续租和终结使用条件更新，不采用“先查后改”代替 CAS。
- 工具终态只能从预期状态迁移，晚到结果不能覆盖 `UNKNOWN`。
- `arguments_json` 使用 `LONGTEXT` 保存模型原文。格式错误参数必须能进入 Tool Runtime 并转换为模型可见失败，不能在数据库 JSON 校验阶段丢失。
- Thread 活动任务约束需要和 Runtime 的内存索引共同验证，数据库才是跨 JVM 最终事实。
- 所有时间使用 UTC `Instant`。

## 7. 数据库迁移

- `V1__create_agent_core.sql`：Thread、Turn 和 Item 基础结构；
- `V2__create_runtime_harness.sql`：Task、Step、Transcript、Tool Ledger 和 Input Queue；
- `V3__bind_thread_workspace.sql`：Thread 工作区逻辑绑定；
- `V4__create_context_snapshots.sql`：Step 世界状态快照和有序分区。


世界状态快照在模型请求发出前写入；最近已完成步骤查询用于下一 Step 的差异注入和进程恢复。分区正文使用 `LONGTEXT` 保真，Section ID 与顺序通过唯一键和主键约束。
