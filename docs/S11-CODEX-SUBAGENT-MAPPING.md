# 阶段 11：Codex Subagent 对齐说明

## 1. 参考基线

本阶段固定参考 OpenAI Codex 开源仓库提交：

```text
21db216db05d13713f09189fc44872d22cf47fc4
```

重点源码：

- `codex-rs/core/src/agent/control.rs`
- `codex-rs/core/src/agent/control/spawn.rs`
- `codex-rs/core/src/agent/control_tests.rs`
- `codex-rs/core/src/tools/handlers/multi_agents_v2.rs`
- `codex-rs/core/src/tools/handlers/multi_agents_v2/*.rs`
- `codex-rs/core/src/tasks/review.rs`
- `codex-rs/core/src/rollout_budget.rs`

该文档只陈述从上述固定源码可以验证的语义。桌面端 Worktree、云端调度和交付 UI 未公开的
部分不会用推测补齐。

## 2. 概念映射

| Codex | Infinity Agent | 说明 |
|---|---|---|
| `AgentControl` | `AgentControl` | 根 Agent 树共享控制面 |
| spawned thread | `SubagentNode.threadId` + `AgentThread` | 子代理是完整会话，不是函数 |
| agent path / nickname | `canonicalPath` / `taskName` | 稳定路径用于树内定位 |
| agent registry / residency | `CollaborationStore` | MySQL 持久化是 Infinity 适配 |
| execution limiter | 根树执行许可 | 容量不足时可取消等待 |
| rollout budget | 根树限制 + `ProductionGovernance` | 配额存储是 Infinity 适配 |
| fork none/all/last N | `HistoryFork` | Infinity 以过滤后的上下文片段回放 |
| v2 multi-agent tools | `CollaborationToolSource` | 六个工具名称与动作一致 |
| child input queue | `MailboxEntry` + Steer/新 Turn | send 与 followup 语义分离 |
| `ReviewTask` | `ReviewSessionTask` | 独立 SessionTask 类型 |

## 3. 六个协作工具

阶段 11 只公开 Codex v2 对应动作：

```text
spawn_agent
send_message
followup_task
wait_agent
list_agents
interrupt_agent
```

- `spawn_agent` 创建独立 Thread 和工作区，并继承配置与受控历史；
- `send_message` 只发送消息，不唤醒空闲 Agent；
- `followup_task` 空闲时启动新 Turn，活动时在安全点投递；
- `wait_agent` 返回紧凑状态，不返回 Mailbox 正文；
- `list_agents` 限定当前根树；
- `interrupt_agent` 中断当前 Turn，不删除 Agent。

没有增加通用 DAG、语义路由器、投票代理或自动合并工具。

## 4. 并发和生命周期

Codex 的 AgentControl 在一个根树内共享 Agent 数量、驻留和执行限制。Infinity 通过 MySQL
根树计数行和执行许可保存相同不变量：

- 路径、总量和深度在 `reserve` 中原子裁决；
- 执行容量不足时等待共享许可，不把瞬时背压当作子任务失败；
- 子代理终态用状态 CAS，晚到完成不能覆盖中断；
- Mailbox 用公开消息 ID 幂等；
- 控制面重启时重新注册已持久化 Worktree，不能静默回退父工作区。

Codex 使用 Tokio 异步任务。Infinity 只在真正跨生命周期的子 Agent 完成边界使用
`CompletionStage`；工具适配、Mailbox 查询和容量等待保持同步、可取消，避免把 Rust async
机械翻译成多层 Java Future。

## 5. 历史 Fork

Codex 可以从父 Rollout 获取并清洗结构化模型历史，支持不继承、全部继承和最近 N 个 Turn。
Infinity 当前过滤：

```text
USER
ASSISTANT_TEXT
ASSISTANT_TOOL_CALL
TOOL_RESULT
```

随后以有界 `<forked-parent-history>` 低信任上下文交给子 Agent。供应商私有 reasoning、
旧世界状态和用量提示不继承。

这是 **Infinity 工程适配**：语义相近，但不是 Codex 结构化 Response Item fork 的一比一实现。

## 6. ReviewTask

Codex `ReviewTask` 是独立 `SessionTask`，使用审查提示并限制危险能力。Infinity 对应：

- `TaskKind.REVIEW`
- `ReviewSessionTask`
- REVIEW 工具目录只保留 `READ_ONLY`
- 排除 collaboration 与远端 MCP 命名空间
- 审查请求使用固定 rubric

当前输出使用文本回退，没有把尚未进入 `model-spi` 的 Codex 结构化 Review Finding 假装成
已实现能力。Codex 固定源码明确关闭 Web Search、Collab 与 MultiAgent；Infinity 额外排除
远端 MCP，是统一副作用字段不足以证明其不使用网络或外部凭证时的安全适配。

## 7. Worktree 与交付边界

`GitWorktreeSubagentWorkspace` 使用控制面固定参数创建 detached Worktree，模型不能提供绝对
路径、基线或 Git 参数。Worktree 供应是 **Infinity 工程适配**。

Commit/Push 通过已有 `exec_process`、Policy、Approval 和 Worker 执行。PR/CI 只有在配置
真实 MCP 或外部连接器时才存在。公开 Codex Core 没有足够证据支持在本项目中自由增加一个
伪 GitHub PR 实现。

## 8. 未对齐或待场景验证

- 结构化 Response Item 历史 fork 尚未对齐；
- Worktree 结果整合由宿主审查/交付层负责；
- 子代理跨进程强杀和 MySQL 许可恢复需要真实场景测试；
- Review 结构化 Finding 尚未进入 Provider 无关 SPI；
- 产品级 Agent UI、云容器和远端调度未由公开源码证明。
