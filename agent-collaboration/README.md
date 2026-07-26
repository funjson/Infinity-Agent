# agent-collaboration

## 1. 模块职责

该模块实现 Codex 多代理 v2 的父子 Agent 控制语义。这里的“多 Agent”特指 **subagent**：
父 Agent 把边界清晰的子任务交给一个拥有独立 Thread、Runtime 和工作区的子 Agent，而不是
引入通用 DAG、Actor 平台或自由编排框架。

模块负责：

- 根 Agent 树、规范任务路径、嵌套深度和总量限制；
- `spawn_agent`、`send_message`、`followup_task`、`wait_agent`、`list_agents`、
  `interrupt_agent` 六个 Codex v2 协作工具；
- 持久化 Mailbox、幂等消息标识和紧凑游标；
- 根树共享执行并发限制；
- 子代理终态通知和旧回调竞争保护；
- 子代理 Runtime 与独立工作区的抽象端口。

Git Worktree 供应和 MySQL 多节点存储属于 **Infinity 工程适配**。Codex 开源 Core 可以确认
父子 Agent、Mailbox、共享执行限制和历史 fork 语义，但桌面端 Worktree 供应细节不在当前固定
源码中公开。

## 2. 架构位置

```text
模型
  ↓ 六个 collaboration 工具
CollaborationToolSource
  ↓
AgentControl（根树控制面）
  ├── CollaborationStore（节点、许可、Mailbox）
  ├── SubagentRuntime（完整 Thread/Turn/Runtime）
  └── SubagentWorkspace（独立可写工作区）
```

协作工具仍然经过普通 `ToolCallRuntime`、Policy、工具账本、超时和取消边界。该模块不会绕过
Harness 直接执行模型或工具。

## 3. 核心流程

### 3.1 创建子代理

```text
spawn_agent
  ↓
校验 task_name、历史 fork 和父 Agent
  ↓
供应独立工作区
  ↓
原子预留根树路径、总量和深度
  ↓
可取消等待根树执行许可
  ↓
CREATED → RUNNING
  ↓
SubagentRuntime.start
  ↓
独立 Thread / Turn / Agent Runtime
  ↓
终态 CAS + 释放许可 + 父 Mailbox 完成通知
```

执行许可采用同步、可取消的工具线程等待。这样保留 Codex 共享限制器的背压语义，又不会再
引入一层 `CompletableFuture` 或常驻调度器。等待期间节点保持 `CREATED`，尚未开始模型采样。

### 3.2 消息与后续任务

- `send_message`：只持久化 Mailbox，不主动启动空闲 Agent；
- `followup_task`：目标活动时通过 Steer 在安全点注入，目标空闲时启动新 Turn；
- `wait_agent`：只返回游标、数量和消息类型，不返回正文；
- `interrupt_agent`：中断目标当前 Turn，保留 Agent 身份供后续任务使用；
- `list_agents`：只允许查看请求方所属根树，不能跨树枚举。

### 3.3 重启恢复

`CollaborationStore.listAll()` 提供控制面启动恢复视图。宿主适配器必须通过
`SubagentWorkspace.restore()` 重新登记持久化工作区；恢复不得创建新 Worktree，也不得信任
数据库中的绝对路径。活动节点的工作区无法恢复时，控制面应失败关闭，不能在错误目录继续任务。

## 4. 核心类型

- `AgentControl`：根 Agent 树控制面和六个动作的核心语义；
- `CollaborationToolSource`：把六个动作注册为稳定 Agent Tool；
- `CollaborationToolCodec`：协作工具参数与结果的 JSON 边界；
- `CollaborationStore`：节点、执行许可和 Mailbox 的持久化端口；
- `InMemoryCollaborationStore`：单进程测试存储；
- `SubagentRuntime`：把子代理映射到完整 Agent Runtime 的端口；
- `SubagentWorkspace`：独立工作区供应与重启恢复端口；
- `SubagentNode`：子代理身份、父子关系、任务路径和工作区快照；
- `SubagentStatus`：子代理生命周期状态；
- `HistoryFork`：不继承、全部继承或最近 N 个 Turn；
- `MailboxEntry`：带公开幂等标识和目标游标的代理间消息。

六个工具使用一个参数化内部适配器，而不是六个重复薄类。该结构减少了工具定义、异常转换和
目录元数据的重复包装；六个公开工具名和参数契约仍然保持独立。

## 5. 状态与并发不变量

- 一个根树内规范任务路径唯一；
- 总子代理数和最大深度在持久化层原子裁决；
- 根树执行许可跨进程共享，容量不足时等待而不是丢弃 Agent；
- `RUNNING` 终态使用 CAS，晚到完成不能覆盖已经发生的中断；
- Mailbox 使用公开消息 ID 幂等追加，目标游标严格递增；
- 子代理拥有独立可写工作区，不能共享父 Agent 工作目录；
- 父子协作不会提升工具、网络、工作区或 Secret 权限。

## 6. 当前边界

- Codex 结构化历史 fork 当前映射为经过过滤、有界的低信任上下文片段，这是
  **Infinity 工程适配**；
- 子代理 Worktree 的合并、Cherry-pick 和产品 UI 审查属于宿主交付层，本模块不自行增加
  Codex v2 不存在的 `apply_subagent_patch` 工具；
- Commit、Push、PR 不在本模块伪装为内置能力。Commit/Push 走已有受控执行工具和 Policy；
  PR/CI 只有配置真实 MCP 或外部集成时才可用。

## 7. 测试

模块单元测试：

```text
.\mvnw.cmd -pl agent-collaboration -am test
```

真实 MySQL、Worktree 和跨控制面恢复需要在集成环境另行执行，不能由内存替身代替。
