# 阶段 5：Codex Execution Harness 对齐说明

## 1. 文档目的

本文说明 Infinity Agent 阶段 5 的受控修改、进程执行、审批、Sandbox 和 Turn Diff 如何参考
Codex 公开实现。目标是保持职责、调用顺序、并发边界和失败语义可解释，不要求 Java 类型与
Rust 类型一一对应。

本文的 Codex 源码基线固定为：

```text
openai/codex
commit: 21db216db05d13713f09189fc44872d22cf47fc4
```

若后续升级参考提交，必须重新核对本文件中的源码路径和结论。当前公开源码不能证明的行为，
本文不会用推测补齐。

## 2. Codex 参考语义

| Codex 源码位置 | 可确认的职责 |
|---|---|
| `codex-rs/core/src/tools/orchestrator.rs` | `ToolOrchestrator` 集中编排审批、Sandbox 选择、执行尝试和 Sandbox 拒绝后的升级重试；审批与 Sandbox 是两个边界。 |
| `codex-rs/core/src/tools/parallel.rs` | `ToolCallRuntime` 根据工具是否支持并行获取 `RwLock` 读锁或写锁；并行安全工具可重叠，排他工具形成屏障；取消有独立终态处理。 |
| `codex-rs/core/src/tools/approvals.rs` | 工具审批由统一路径解析和等待，不由具体工具自行绕过；审批结果能够复用，但仍受调用上下文约束。 |
| `codex-rs/core/src/tools/sandboxing.rs` | `ToolRuntime`、`SandboxAttempt`、审批要求与 Sandbox 权限分别表达，批准操作不等于取消技术隔离。 |
| `codex-rs/core/src/tools/handlers/unified_exec/exec_command.rs` | Unified Exec 解析结构化命令、选择 Sandbox，并把执行委托给执行运行时；Sandbox 拒绝有明确失败/升级语义。 |
| `codex-rs/core/src/tools/runtimes/apply_patch.rs` | Apply Patch 在执行运行时中应用补丁并产生已执行变化，而不是把模型计划直接当作修改事实。 |
| `codex-rs/core/src/turn_diff_tracker.rs` | `TurnDiffTracker` 只吸收精确 `AppliedPatchDelta`，保存本轮基线与当前内容；非精确变化会使差异失效。 |

以上证据支持“工具编排、审批、Sandbox、执行和差异跟踪相互分层”的结论，但不支持声称
Codex 使用 Docker、HTTP Worker、MySQL Approval 表或 Infinity 的 Java 接口。

## 3. 概念映射

| Codex 概念 | Infinity Agent 实现 | 映射说明 |
|---|---|---|
| `ToolCallRuntime` | `agent-runtime` 的 `ToolCallRuntime` | 固定 Step 工具目录，建立并行/排他栅栏，处理超时、取消和持久化终态。 |
| `ToolOrchestrator` 的审批阶段 | `ToolAuthorizationRuntime`、`policy-engine` | 工具先把不可信参数归一化为精确权限，再得出 `ALLOW`、`DENY` 或 `ASK`。 |
| `ExecApprovalRequirement` | `PolicyDecision` | `AllowDecision`、`DenyDecision`、`AskDecision` 表达三态授权结果。 |
| Server approval request | `ApprovalRequestPort`、`ApprovalDecisionPort`、`MySqlApprovalStore` | MySQL 持久化等待与恢复是 **Infinity 工程适配**。 |
| `ToolRuntime` / Unified Exec | `execution-spi`、`tools-execution` | 工具只解析参数和映射结果；真实进程与写入跨 `ExecutionGateway`。 |
| Sandbox Policy / Sandbox Manager | `SandboxProfile`、`sandbox-docker` | Docker 是 **Infinity 工程适配**；模型不能选择镜像、网络或资源上限。 |
| 本地执行宿主 | 独立 `worker` 进程 | 跨 JVM、内部 HTTP 和 Token 认证是 **Infinity 工程适配**。 |
| Apply Patch | `ApplyPatchTool`、`CodexPatchParser`、`SandboxPatchEntrypoint` | 控制面预计算变化，Worker 在写入前复核旧内容摘要和路径。 |
| Unified Exec 首次命令 | `ExecProcessTool`、`ProcessExecutionRequest` | 使用 `program + arguments[]`，不接受 Shell 字符串。当前没有实现 Codex 后台会话和 stdin 续写。 |
| `TurnDiffTracker` | `tools-execution` 的 `TurnDiffTracker` | 只聚合 Worker 确认的精确 Patch Delta；未追踪进程写入会使本轮差异永久失效。 |

## 4. 阶段 5 实际调用流程

```text
模型返回 Tool Call 批次
        ↓
ToolCallRuntime 校验 Call ID、Step 工具目录和既有 Tool Ledger
        ↓
为每个调用写入 PLANNED 执行事实
        ↓
ToolAuthorizationRuntime 对整批调用逐个预授权
        ├── DENY：PLANNED → FAILED，形成模型可见结果
        ├── ASK：保存 ApprovalRequest，Task → WAITING_APPROVAL
        └── ALLOW：进入待派发集合
        ↓
整批授权全部结束后才提交 Future
        ↓
PARALLEL_SAFE 获取共享许可 / EXCLUSIVE 获取排他许可
        ↓
Tool Ledger：PLANNED → RUNNING（进入可能产生副作用的 AgentTool）
        ↓
工具参数解析与 Workspace、Revision、Profile 指纹复核
        ↓
ExecutionGateway → 独立 Worker → Docker Sandbox
        ↓
Worker 返回回执、状态和有界结果
        ↓
Tool Ledger CAS 收口终态
        ↓
按模型原始 Call 顺序形成 Observation
```

“先完成整批授权，再提交任何 Future”是 Infinity 为异步批次增加的安全不变量：若批次中某个
调用需要人工审批，同批兄弟调用不能在任务挂起前抢先产生副作用。该事务化批次组织不是 Codex
公开源码中的同名组件，属于 **Infinity 工程适配**。

## 5. Approval 与 Sandbox 的关系

两者解决不同问题：

```text
Policy / Approval：本次操作是否被允许继续
Sandbox Profile：即使被允许，操作在技术上最多能做什么
```

因此：

1. `APPROVE` 只允许进入派发边界，不能修改 `SandboxProfile`；
2. Sandbox Profile 由可信配置选择并以完整指纹绑定；不可变镜像 digest、非 root UID/GID、
   stdin/stdout 和资源上限都属于该指纹；
3. Worker 必须用本地可信 Profile 再次复核，不能相信控制面或模型提交的能力字段；
4. 旧审批只有在 Task Attempt、参数哈希、Workspace Revision 和权限指纹均未改变时才有效；
5. `DECLINE` 转为模型可见工具失败；取消 Turn 与拒绝单次工具不能混为一类结果。

## 6. Dispatch Boundary 与恢复语义

Infinity 使用 Tool Ledger 表达外部副作用是否可能已经开始：

```text
PLANNED
  ├── 审批拒绝/派发前取消 → FAILED 或 ABORTED
  └── Runtime 即将调用 AgentTool.execute → RUNNING

RUNNING
  ├── 明确成功 → SUCCEEDED
  ├── 明确失败 → FAILED
  ├── 明确取消且能证明终止 → ABORTED
  └── Worker 失联或副作用不确定 → UNKNOWN
```

`UNKNOWN` 不能伪装成可安全重试的普通失败。非幂等工具必须进入人工对账；旧执行者的晚到成功
只能通过 `RUNNING → SUCCEEDED` CAS 写入，不能覆盖已经收口的 `UNKNOWN`。

Infinity 当前把“进入 AgentTool 实现”作为保守派发边界，而不是等待 Worker 回执。这样崩溃若发生
在 AgentTool 入口和 Worker 接收之间，账本也会进入 `UNKNOWN` 并要求按确定性 executionId 查询或
对账；它可能产生保守的未知状态，但不会错误宣称副作用没有发生。

稳定 `executionId`、跨进程状态查询和 MySQL Tool Ledger 是 **Infinity 工程适配**，用于在 Java
控制面、Worker 和数据库之间保持上述 Codex 风格的执行事实边界。

## 7. 并行与顺序不变量

- 只有工具定义为 `PARALLEL_SAFE` 且当前模型 Step 允许并行时，调用才可共享执行许可；
- `EXCLUSIVE` 工具等待已经进入的共享调用结束，并阻止新调用进入；
- 栅栏只约束当前批次/Step，不把不同 Thread 错误串行化；
- 工具可以乱序完成，但 Observation 必须按模型原始 Tool Call 顺序回传；
- 取消或 Fatal 结果必须关闭同批未完成调用，不能把悬挂 `PLANNED/RUNNING` 带到下一 Step。

该语义直接参考 Codex `tools/parallel.rs` 的读写锁模型。

## 8. Apply Patch 与 Turn Diff 不变量

`ApplyPatchTool` 的计划和事实分离：

1. 控制面解析完整 Patch、规范化所有相对路径并读取旧内容；
2. 每个文件变化绑定旧内容 SHA-256；任一输入失败则整次请求不派发；
3. Worker 在容器内再次校验路径、符号链接和旧内容哈希；
4. 写入成功后返回 `AppliedPatchDelta`；只有 `exact=true` 才能进入 Turn Diff；
5. `TurnDiffTracker` 聚合 Add、Update、Delete、Move 链，输出本轮净变化；
6. `exec_process` 或非精确 Patch 可能造成无法追踪的写入，因此 Tracker 单向进入
   `INVALIDATED` 并清除已缓存源码和差异。

当前 Turn Diff 是进程内、内容精确但行级粗粒度的实现；它不是 Git `HEAD` 差异，也没有持久化到
Rollout。该边界必须向客户端显式展示，不能把失效状态伪装成“没有变化”。

## 9. Docker Worker 的 Infinity 工程适配

Codex 本地实现按平台选择原生 Sandbox；Infinity 阶段 5 为跨 JVM Java 部署选择独立 Worker 和
Docker，不能描述成 Codex 原生拓扑。当前安全配置包括：

- 由可信 Profile 指定且与宿主 Workspace 权限匹配的非 root UID/GID、删除 Linux capabilities、
  `no-new-privileges`；
- 根文件系统只读，`/tmp` 使用受限 tmpfs；
- 网络默认关闭；
- CPU、内存、PID、临时空间、输入输出和总截止时间上限；
- 只挂载管理员登记的 Workspace；
- `.git` 只读覆盖并遮蔽常见凭证路径；扫描受条目、深度、保护路径和总 deadline 预算约束，
  无法完整检查时失败关闭；
- 镜像只允许不可变 digest 或 image ID，Profile 指纹与 Worker 回执共同检测配置漂移；
- Sandbox 容器不挂载 Docker Socket、宿主机凭证或宿主机环境变量；
- 控制面不能直接依赖 `sandbox-docker` 或执行模型命令。

## 10. 当前范围边界

阶段 5 当前实现不能被表述为完整 Codex Unified Exec：

1. `exec_process` 只覆盖首次进程启动，不支持后台会话轮询和 stdin 续写；
2. `run_tests`、`run_build` 当前通过受控 `exec_process` 表达，没有独立工具协议；
3. Worker execution ledger 仍在进程内，只保留最近 N 个终态查询窗口；Worker 重启或窗口外，
   控制面不能依赖 Worker 证明幂等，未收口执行必须视为 `UNKNOWN`；
4. Turn Diff 尚未持久化，Task 终结后的精确生命周期释放需要组合根负责；
5. Docker、真实文件系统、网络隔离和进程组终止必须通过实际环境测试，静态检查不能证明；
6. 阶段 5 不包含 Shell 字符串工具、任意 Docker 参数、宿主机直接执行或自动部署操作。

## 11. 相关模块

- `execution-spi`
- `policy-engine`
- `tools-execution`
- `sandbox-docker`
- `worker`
- `agent-runtime`
- `store-mysql`
- `control-plane`

具体验收矩阵见 [S5-ACCEPTANCE.md](S5-ACCEPTANCE.md)。
