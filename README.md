# Infinity Agent（无限 Agent）

Infinity Agent 是一个使用 Java 21、Spring Boot 4 和 MySQL 构建的多模型通用 Agent Runtime。项目以 OpenAI Codex 公开的 Runtime 设计为主要参考，但保持独立实现；软件工程与代码仓库只是当前第一个落地和验收执行域，不是 Runtime 的能力边界。模型协议、工具能力、执行编排、持久化和控制面通过明确模块边界隔离。

项目不把 Codex 的具体 Rust 类型机械翻译成 Java，也不为“看起来完整”自行发明产品能力。每个核心流程必须能够说明对应的 Codex 参考语义；因 Java、MySQL 或跨进程部署产生的差异，会明确标记为 **Infinity 工程适配**。

## 当前版本

```text
版本：0.10.0-SNAPSHOT
当前工作分支：client-c3（Windows 客户端 C3 可测试与可观察基线）
Java：21
Spring Boot：4.1.0
数据库：MySQL 8.4
日志：SLF4J API + 自封装 InfinityLogger + Logback
JSON：Jackson 3（tools.jackson.*）
```

V3 没有盲目增加 Agent 功能，而是把 V2 的验证型代码重构为后续阶段可持续演进的工程基线：

- 修正 Spring Boot 4 的 Jackson 3 `JsonMapper` 使用方式；
- Runtime 从单一平铺包拆分为 API、Submission、Scheduler、Harness、Step、Tool、Recovery 等职责包；
- 新增独立 `infinity-common-logging` 模块和 Logback MDC 规范；
- 所有主源码命名类型、显式构造器和方法（包括核心私有方法）均使用中文 Javadoc；
- Harness、任务调度、Steer、工具派发、并行栅栏、中断和恢复的关键分支均增加中文设计注释；
- 每个 Maven 模块提供中文 `README.md`，包含模块职责、核心流程和类清单；
- 保持并扩展 Agent Runtime/Harness 确定性验收。

## 模块

| 模块 | 职责 | 文档 |
|---|---|---|
| `infinity-common-logging` | 安全日志门面、MDC 和 Logback 上下文 | [模块说明](infinity-common-logging/README.md) |
| `agent-domain` | Thread、Turn、Task、Step、Transcript、Tool Ledger | [模块说明](agent-domain/README.md) |
| `agent-rollout` | canonical Rollout、Replay、Checkpoint 与历史回滚契约 | [模块说明](agent-rollout/README.md) |
| `agent-goal` | Codex Goal Extension 与 update_plan 的纯 Java 领域实现 | [模块说明](agent-goal/README.md) |
| `agent-compaction` | Step 安全点上下文压缩、Token 预算和 Replacement History | [模块说明](agent-compaction/README.md) |
| `agent-memory` | 两阶段长期记忆提取、全局整合和渐进读取 | [模块说明](agent-memory/README.md) |
| `agent-skills` | Skill 元数据发现与 `SKILL.md` 渐进加载 | [模块说明](agent-skills/README.md) |
| `context-source-spi` | Web、RAG 和知识源的受控 Context Source 契约 | [模块说明](context-source-spi/README.md) |
| `agent-mcp` | 官方 MCP Java SDK 客户端与统一 AgentTool 适配 | [模块说明](agent-mcp/README.md) |
| `agent-collaboration` | Codex v2 Subagent 树、Mailbox、共享限制和六个协作工具 | [模块说明](agent-collaboration/README.md) |
| `production-governance` | 租户、配额、成本、Secret、Evals 和发布治理 | [模块说明](production-governance/README.md) |
| `model-spi` | Provider 无关模型请求、消息、输出和异常 | [模块说明](model-spi/README.md) |
| `tool-spi` | 工具定义、副作用、并行性、幂等性和结果 | [模块说明](tool-spi/README.md) |
| `execution-spi` | 独立执行网关、沙箱配置、进程与补丁协议 | [模块说明](execution-spi/README.md) |
| `policy-engine` | 参数级权限、Policy 决策与持久化 Approval 契约 | [模块说明](policy-engine/README.md) |
| `app-server` | 面向富客户端的协议 v2、模型目录、stdio JSONL、Thread/Turn、Item 与审批请求 | [模块说明](app-server/README.md) |
| `agent-runtime` | Submission、Scheduler、Harness、Step、Tool 和 Recovery | [模块说明](agent-runtime/README.md) |
| `model-fake` | 确定性和脚本化测试模型 | [模块说明](model-fake/README.md) |
| `model-openai` | OpenAI Responses 与 Chat Completions 双协议适配 | [模块说明](model-openai/README.md) |
| `workspace-core` | 安全工作区、AGENTS.md、文件/Git 只读能力和仓库上下文快照 | [模块说明](workspace-core/README.md) |
| `tools-repository` | 六个受控代码仓库只读 Agent Tool | [模块说明](tools-repository/README.md) |
| `tools-execution` | `apply_patch`、结构化进程与精确 Turn Diff | [模块说明](tools-execution/README.md) |
| `sandbox-docker` | Worker 内可信 Docker Sandbox 执行适配 | [模块说明](sandbox-docker/README.md) |
| `worker` | 独立执行服务、工作区注册与 Worker 内部认证 | [模块说明](worker/README.md) |
| `store-mysql` | MySQL 状态、Lease、Rollout、审批、Goal/Plan 和输入队列 | [模块说明](store-mysql/README.md) |
| `control-plane` | Spring Boot 4 API、Bean 组装、启动恢复和 Logback | [模块说明](control-plane/README.md) |
| `client-windows` | Electron 主进程、Attempt 隔离 Reducer、诊断日志与 React Windows 客户端；不进入 Maven Reactor | [模块说明](client-windows/README.md) |

核心依赖方向：

```text
control-plane
  ├── app-server
  ├── agent-runtime
  ├── model-openai
  ├── agent-rollout / agent-goal / agent-compaction / agent-memory
  ├── agent-skills / context-source-spi / agent-mcp
  ├── agent-collaboration / production-governance
  ├── workspace-core / tools-repository / tools-execution
  ├── execution-spi / policy-engine
  └── store-mysql

worker → sandbox-docker → execution-spi

tools-repository / tools-execution
  ├── tool-spi / execution-spi
  └── workspace-core

agent-collaboration
  ├── agent-runtime / agent-domain
  ├── tool-spi
  └── production-governance（控制面适配）

agent-runtime
  ├── infinity-common-logging
  ├── agent-domain
  ├── agent-compaction
  ├── model-spi
  ├── tool-spi
  └── policy-engine
```

`agent-domain`、`model-spi` 和 `tool-spi` 不依赖 Spring。`agent-runtime` 不依赖 MySQL Driver、Spring Boot 或具体模型厂商 SDK。

## Windows 客户端一键启动

已安装 JDK 21、Node.js 22.12+ 和 Docker Desktop 的 Windows 开发机，可以在仓库
根目录双击：

```text
start-windows-client.cmd
```

或者在 PowerShell 中执行：

```powershell
.\scripts\start-windows-client.ps1
```

脚本会检查环境、启动并等待 MySQL、构建 Java App Server、按锁文件准备客户端依赖、构建并
启动 Electron。客户端退出后，如果 MySQL 是由本脚本启动的，脚本会停止容器释放 CPU 和内存，
但不会删除 `mysql-data` 数据卷。需要保留 MySQL 运行时使用：

```powershell
.\scripts\start-windows-client.ps1 -KeepMySqlRunning
```

本地构建默认最多向 JVM 暴露 4 个处理器，Maven 构建堆上限为 1 GiB，Node 构建堆上限为
512 MiB；这些限制只影响脚本启动的构建和客户端进程。

模型供应商仍通过现有环境变量显式启用；脚本不会读取、打印或复制 API Key。

## 阶段三能力

阶段三新增官方 OpenAI Java SDK 适配层，并保持 Runtime 与厂商协议解耦：

- OpenAI 与兼容 Responses API 的服务使用 `OpenAiResponsesModelGateway`；
- DeepSeek、GLM、Kimi 等兼容服务使用 `OpenAiChatCompletionsModelGateway`；
- `RoutingModelGateway` 按 Thread 的 `providerId` 选择具体协议；
- SDK 内置重试关闭，由 Agent Runtime 统一执行重试、退避和审计；
- Responses reasoning 与显式开启的 Chat `reasoning_content` 作为 Provider State 有序持久化和回放；
- API Key 不进入日志、Transcript 或异常摘要。

阶段 4.2 在同步协议基线之上增加了 Responses 与 Chat Completions 的真实流式入口；
同步网关仍通过同一类型化事件契约进入 Runtime。`model-fake` 只用于测试，不会在生产
控制面中充当无配置回退。

详细范围和验收标准见 [阶段三验收文档](docs/PHASE-3-ACCEPTANCE.md)。


## 阶段四能力

阶段四在已有 Runtime 和模型双协议 Adapter 之上加入 Context Harness 与安全仓库探索：

- Thread 绑定逻辑 `WorkspaceRef`，领域层不保存宿主机绝对路径；
- `WorkspaceRegistry` 由控制面登记真实根目录和默认工作目录；
- 路径解析拒绝绝对路径、`..`、敏感目录、凭证文件和符号链接逃逸；
- `ProjectInstructionLoader` 从项目根到当前目录加载 `AGENTS.override.md`、`AGENTS.md` 和后备文件；
- `list_files`、`read_file`、`search_text`、`git_status`、`git_diff`、`git_log` 全部有界且只读；
- `RepositoryContextService` 构建安全边界、工作区、项目指令、Git 状态和工具说明五个稳定分区；
- 每个 Step 在模型请求前持久化精确 `WorldStateSnapshot`；
- 首步全量注入，后续步骤只注入变化或删除的 Section；
- MySQL 保存 Step 快照和有序分区，支持中断恢复和漂移判断。

详细范围和测试矩阵见 [阶段四验收文档](docs/PHASE-4-ACCEPTANCE.md) 与 [Codex Context Harness 对齐分析](docs/CODEX-CONTEXT-HARNESS-ALIGNMENT.md)。

## 阶段 4.2 能力

阶段 4.2 把模型调用从“等待完整对象返回”调整为 Runtime 主动拉取的类型化事件流：

- `ModelTextDelta` 与 `ModelToolArgumentsDelta` 只用于实时观察，不写入 Transcript；
- Responses `output_item.done` 映射为权威 `ModelOutputItemCompleted`；
- Responses `response.completed/failed/incomplete` 映射为一次 sampling 的明确终态；
- Chat Completions 没有 item-done 边界，必须读到 `finish_reason` 并完整结束物理流后再合成完成项；
- 物理 EOF 不能替代协议终态，异常断流按可重试传输失败处理；
- 取消信号会主动关闭 SDK 流，避免阻塞读取只能等待网络超时；
- 观察器异常被安全隔离，不能触发重复模型请求；
- 非正常 sampling 只保留完成文本与 Provider State，不派发该响应中的工具调用。

Codex 在 Responses `OutputItemDone` 后即可记录输出并启动工具 Future。Infinity 当前为保持
Chat 兼容协议、MySQL 事务和跨进程恢复语义一致，会先拉取到 sampling 终态，再原子写入
同一响应的完成项并派发工具。这是明确的 **Infinity 工程适配**，不是 Codex 原生实现。

详细语义与差异见 [S4.2 Codex 流式语义映射](docs/S4-2-CODEX-STREAMING-MAPPING.md)。

## 阶段五能力

阶段五把写入和进程执行放到受控 Tool Harness 中：

- `ToolAuthorizationRuntime` 在整个工具批次派发前完成 Policy 与 Approval；
- `ASK` 会持久化审批请求并把 Task 移入 `WAITING_APPROVAL`，同批兄弟工具不会提前执行；
- `apply_patch` 与 `exec_process` 只通过独立 Worker 的 `ExecutionGateway` 执行；
- Worker 使用可信 Sandbox Profile 二次校验 Docker 镜像、网络、挂载和资源边界；
- Tool Ledger 的 `PLANNED/RUNNING/UNKNOWN` 与 task attempt 阻止恢复时盲目重放副作用；
- `TurnDiffTracker` 只展示可由精确 Patch Delta 证明的变化，非精确写入返回 `INVALIDATED`。

独立 HTTP Worker 与 MySQL Approval 是 **Infinity 工程适配**。详细映射见
[阶段五 Codex Execution Harness 映射](docs/S5-CODEX-EXECUTION-HARNESS-MAPPING.md)。

## 阶段六能力

阶段六把历史和恢复事实收口为追加式 Rollout：

- 新 Thread 以 `SESSION_META` 开始严格连续的 canonical Rollout；
- Transcript、客户端安全 Item 与工具状态用版本化稳定载荷追加，delta 不作为恢复事实；
- `RolloutReplayer` 可从空状态或 checkpoint + tail 纯函数重建可见历史；
- Thread 回滚只追加 marker 并调整模型可见投影，不删除原始事实、不撤销外部副作用；
- Rollback、Transcript 可见性、`HISTORY_ROLLED_BACK` Item 与 Outbox 同事务提交；
- SSE 使用持久化 Item sequence 和 `Last-Event-ID` 补发，Outbox 只负责提交后唤醒；
- 命令输出遵循 Codex 的有界结果语义：Worker 持续排空物理流，只把受预算约束的
  stdout/stderr 预览作为执行结果和恢复事实，不自行增加外部 Artifact 输出链。

详细映射见 [阶段六 Codex Rollout 映射](docs/S6-CODEX-ROLLOUT-MAPPING.md)。

## 阶段七能力

阶段七按 Codex Goal Extension 实现跨 Turn 长任务延续：

- 一个 Thread 当前最多一个 Goal，保持六种公开状态和显式 Token 预算；
- 注册 `create_goal/get_goal/update_goal/update_plan`，不增加关键词意图分类器；
- Goal/Plan 当前投影与 canonical Rollout 同事务提交，并用 goalId/revision 和 eventId 防止晚到覆盖；
- 每次模型采样按 Step 中冻结的 Goal identity 记账；达到预算时向当前 Turn 注入内部上下文；
- ACTIVE Goal 在 Thread idle 后通过正常 Submission、Task、Lease 与 Harness 启动 continuation；
- 明确硬额度错误把同一采样 Goal 停止为 `USAGE_LIMITED`，其他终止性 Turn Error 停止为
  `BLOCKED`；普通 429 仍按可重试限流处理；
- objective 更新在活动 Turn 中使用 expectedTurnId 的内部 Steer，空闲时启动 continuation；
- 内部 Goal 上下文在 Turn、Inbox、Transcript 和 Item 中与真实 `USER` 输入分开记录；
- Plan 是进度事实，不是 Task 或 Goal 的完成合同。

阶段七没有自行增加 Definition of Done 引擎、意图识别、语义漂移评分或 Subagent。详细映射见
[阶段七 Codex Goal 映射](docs/S7-CODEX-GOAL-MAPPING.md)。

## 阶段八能力

阶段八按 Codex 本地/远端 Compaction 的公开职责引入 Step 安全点压缩：

- 在工具批次之外的采样安全点估算当前可见历史 Token；
- 选择不会拆开 Tool Call/Tool Result 的旧历史前缀，并保留近期尾部；
- 压缩失败时不修改旧历史，只有摘要完成且 MySQL 条件安装成功后才切换投影；
- canonical Rollout 永不删除，模型请求读取“最新压缩摘要 + 未压缩尾部”；
- Local Compactor 使用当前 Provider 生成摘要；Remote 模式只保留真实协议端口，没有统一
  `/compact` 能力时明确回退 Local，不把 Chat Completions 冒充 Codex 后端压缩。

详细映射见 [阶段八 Codex Compaction 映射](docs/S8-CODEX-COMPACTION-MAPPING.md)。

## 阶段九能力

阶段九按 Codex `memories` 的两阶段流水线增加长期记忆：

- 成功根 Task 只进入候选队列，不直接成为长期事实；
- Phase 1 以候选租约和固定并发独立提取 canonical Rollout，避免使用公共 ForkJoin 池；
- Phase 2 以全局单租约串行去重、更新和淘汰记忆；
- 初始上下文只注入紧凑路由摘要，详细内容通过 `search_memory/read_memory` 渐进读取；
- 每份记忆带来源引用和 ACTIVE/STALE/RETIRED 状态，易变事实需要重新验证；
- 用户当前输入、项目规则和实时工具结果优先级始终高于历史记忆。

MySQL Summary/Document/Citation 是多 JVM **Infinity 工程适配**。详细映射见
[阶段九 Codex Memory 映射](docs/S9-CODEX-MEMORY-MAPPING.md)。

## 阶段十能力

阶段十按 Codex 工具注册、Skills、MCP 和外部上下文的公开分层扩展：

- 工具目录区分 `DIRECT`、`DEFERRED` 和 `HIDDEN`，模型初始只看到必要工具；
- `tool_search` 使用稳定元数据检索延迟工具，命中定义从下一 Step 起可见；
- 恢复未完成搜索 Step 时排除该 Step 自己产生的激活，保持原始目录快照；
- Skill 启动时只暴露名称、说明和稳定来源，模型调用 `read_skill` 后才读取正文；
- MCP 使用官方 Java SDK 的 Streamable HTTP Client，远端工具继续走统一 Policy、
  Approval、账本、并行栅栏、超时和取消；
- Web、RAG、知识库只定义真实 `ContextSource` 接口和 citation 结果；未配置 Provider 时
  不注册假工具，也不声称已实现 Deep Research 产品编排。

详细映射见 [阶段十 Codex Extensions 映射](docs/S10-CODEX-EXTENSIONS-MAPPING.md)。

## 阶段十一能力

阶段十一按 Codex 多代理 v2 实现 Subagent，而不是自由扩展通用多 Agent 平台：

- `AgentControl` 维护根树、父子关系、规范路径、总量、深度和共享执行许可；
- 只公开 `spawn_agent/send_message/followup_task/wait_agent/list_agents/interrupt_agent`；
- 子代理运行完整 Thread、Turn 和 Runtime，并使用独立 Git Worktree；
- `send_message` 不启动空闲 Agent，`followup_task` 才触发 Steer 或新 Turn；
- 历史 fork 支持 none/all/last N，供应商私有状态不继承；
- `TaskKind.REVIEW` 使用独立 `ReviewSessionTask` 和只读工具目录；
- 控制面重启恢复 Worktree 注册，终态 CAS 防止晚到完成覆盖中断。

Worktree 供应和 MySQL 根树存储是 **Infinity 工程适配**。详细映射见
[阶段十一 Codex Subagent 映射](docs/S11-CODEX-SUBAGENT-MAPPING.md)。

## 阶段十二能力

阶段十二增加生产治理基线：

- Thread 固定租户，后台任务从持久化事实恢复租户；
- Task 并发、每日 Token/成本和模型价格策略；
- 用量事件幂等，Secret 使用 Task 级短期租约且值不持久化；
- Runtime Telemetry SPI 与 Micrometer/OpenTelemetry 适配；
- 固定 Eval 证据、模型版本激活和回滚门禁；
- 控制面/Worker 分离的 Kubernetes 安全模板。

Codex 公开 Core 无法证明其多租户表、Kubernetes、Secret Broker 和企业计费实现；上述部分均为
**Infinity 工程适配**。详细边界见
[阶段十二生产治理映射](docs/S12-PRODUCTION-GOVERNANCE-MAPPING.md) 和
[阶段十二全局架构审计](docs/ARCHITECTURE-AUDIT-S12.md)。

## App Server 协议 v2 与 Windows 客户端 C3

本阶段在现有 Runtime 和控制面之上增加 Codex 风格的本地富客户端边界：

- `app-server` 提供 initialize/initialized、Thread/Turn、Steer、Interrupt、Item 订阅、
  模型文本 delta 和服务端 Approval 请求；
- stdio 使用有界 JSONL 读写，stdout 只承载协议，业务日志由 Logback 写入 stderr；
- 客户端恢复以持久化 Item sequence 为准，delta 只降低显示延迟；
- 模型重试按 Attempt 隔离，失败尝试的部分正文不会拼入后续成功结果；
- `model/list` 只枚举已启用且登记的脱敏模型目录；
- 客户端诊断面板和有界 UTF-8 文件日志支持本地问题定位；
- `client-windows` 使用 Electron Main 管理唯一 Java 子进程，Preload 暴露窄 IPC，
  React Renderer 不获得 Node、Shell、文件系统或供应商凭证；
- 生产安装包必须携带构建时验证的 Java 21+ Windows x64 JRE，不依赖或修改用户系统 Java；
- JVM、V8、待处理请求、协议行、stderr 尾部、UI Item 和 DOM 数量均有硬上限。

Electron、MySQL Outbox 唤醒和本地 JRE 打包属于 **Infinity 工程适配**；Thread、Turn、Item、
Steer、Interrupt 和 Approval 保持 Codex App Server 的公开参考语义。详细说明见
[App Server 与 Windows 客户端设计](docs/APP-SERVER-WINDOWS-CLIENT.md) 和
[C3 验收标准](docs/APP-SERVER-C3-ACCEPTANCE.md)。

## Runtime 主流程

```text
显式 START：用户消息或内部 continuation
   ↓
SessionSubmissionLoop.start
   ├── 已有活动 Turn：ActiveTurnExists，失败关闭
   └── 无活动 Turn：原子创建 Turn / Task
                         ↓
                  AgentTaskScheduler
                  Lease / Heartbeat
                         ↓
                    AgentHarness
                         ↓
                RegularSessionTask
                         ↓
          Step 安全点 Compaction（按阈值）
                         ↓
        StepContextSnapshot → 持久化 WorldState → ModelInvocationRuntime
                         ↓
       Typed Model Stream → 完成项/终态裁决 → ModelStep
                         ↓
                    ToolCallRuntime
       整批 Policy/Approval → PLANNED → RUNNING → Terminal / UNKNOWN
                         ↓
              独立 Worker / Docker Sandbox
                         ↓
       按模型调用顺序回填 Tool Result → 下一 Step 或终结

成功根 Task
   ↓
Memory Candidate → 有界 Phase 1 → 全局串行 Phase 2
   ↓
Summary World State + search_memory/read_memory

显式 STEER：expectedTurnId + 新输入
   ↓
SessionSubmissionLoop.steer
   ↓
持久化 Inbox（USER 或 INTERNAL_CONTEXT）
   ↓
当前 Turn 的下一安全采样点吸收
```

详细设计见 [agent-runtime/README.md](agent-runtime/README.md)、
[Codex Runtime 对齐分析](docs/CODEX-RUNTIME-ALIGNMENT.md) 与
[S4.1 Codex 参考语义映射](docs/S4-1-CODEX-SEMANTICS-MAPPING.md)。

## 真实工程验收

S4.1 不扩展产品能力，而是把 Codex 的单 Active Turn、SessionTask 终结和中断恢复语义落实为可验证的 Java/MySQL 一致性边界：

- `createActiveTask` 在一个事务中创建 Turn、Task、生命周期 Item 和 `active_task_id`；
- Task 创建不预捕获动态 Workspace Revision；首个 `prepareModelStep` 才原子写入实际 Step、World State、`CONTEXT → USER`，保持 Codex 的首次采样顺序；
- Task attempt 作为 Transcript、Item、Step、Tool 与 Lease 的 fencing token，模型供应商重试使用独立 model attempt；
- Steer 使用持久化 `PENDING → CLAIMED → APPLIED` 收件箱，并在成功终结前再次检查；
- `finalizeTask` 原子收口 Task、Turn、Thread 与终态 Item，同时释放 Active Turn 槽位；
- MySQL Lease 与周期恢复扫描是 Infinity 多进程部署适配，不描述成 Codex 本地 Runtime 的原生组件。

S4.1 已删除伪造第三方 API 的离线编译桩。正式入口只执行源码规范检查、中文 Javadoc 检查和真实 Maven `clean verify`：

```text
Windows：powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
Linux/macOS：bash scripts/verify-s4.sh
```

原有 Runtime、Context Harness、Workspace 和 Repository Tool 场景已经接入 JUnit/Surefire；任一断言失败都会使 Maven Reactor 失败。详细规则见 [S4.1 工程构建与验收门禁](docs/S4-1-BUILD-ACCEPTANCE.md)。

MySQL Testcontainers 需要显式启用，并与默认构建结果分别报告：

```bash
# 全量 Maven 测试
./mvnw -B -ntp clean verify

# MySQL Testcontainers 集成测试
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify

# 启动 MySQL
docker compose up -d mysql

# 启动控制面
./mvnw -pl control-plane -am spring-boot:run
```

## 文档

- [阶段四交付清单](DELIVERY-S4.md)
- [S4.1 工程构建与验收门禁](docs/S4-1-BUILD-ACCEPTANCE.md)
- [S4.1 Codex 参考语义与 Infinity 映射](docs/S4-1-CODEX-SEMANTICS-MAPPING.md)
- [S4.1 验收交接记录](docs/S4-1-VERIFICATION-RESULT.md)
- [S4.2 Codex 流式语义映射](docs/S4-2-CODEX-STREAMING-MAPPING.md)
- [S4.2 验收标准与测试矩阵](docs/S4-2-ACCEPTANCE.md)
- [S4.2 验收交接记录](docs/S4-2-VERIFICATION-RESULT.md)
- [阶段五 Codex Execution Harness 映射](docs/S5-CODEX-EXECUTION-HARNESS-MAPPING.md)
- [阶段五验收标准与测试矩阵](docs/S5-ACCEPTANCE.md)
- [阶段六 Codex Rollout 映射](docs/S6-CODEX-ROLLOUT-MAPPING.md)
- [阶段六验收标准与测试矩阵](docs/S6-ACCEPTANCE.md)
- [阶段七 Codex Goal 映射](docs/S7-CODEX-GOAL-MAPPING.md)
- [阶段七验收标准与测试矩阵](docs/S7-ACCEPTANCE.md)
- [阶段八 Codex Compaction 映射](docs/S8-CODEX-COMPACTION-MAPPING.md)
- [阶段九 Codex Memory 映射](docs/S9-CODEX-MEMORY-MAPPING.md)
- [阶段十 Codex Extensions 映射](docs/S10-CODEX-EXTENSIONS-MAPPING.md)
- [阶段十一 Codex Subagent 映射](docs/S11-CODEX-SUBAGENT-MAPPING.md)
- [阶段十一验收标准](docs/S11-ACCEPTANCE.md)
- [阶段十二生产治理映射](docs/S12-PRODUCTION-GOVERNANCE-MAPPING.md)
- [阶段十二验收标准](docs/S12-ACCEPTANCE.md)
- [阶段十二全局架构审计](docs/ARCHITECTURE-AUDIT-S12.md)
- [App Server 与 Windows 客户端设计](docs/APP-SERVER-WINDOWS-CLIENT.md)
- [App Server C3 验收标准](docs/APP-SERVER-C3-ACCEPTANCE.md)
- [阶段四验收标准](docs/PHASE-4-ACCEPTANCE.md)
- [阶段四变更记录](docs/CHANGELOG-S4.md)
- [Codex Context Harness 对齐分析](docs/CODEX-CONTEXT-HARNESS-ALIGNMENT.md)
- [阶段三交付清单](DELIVERY-S3.md)
- [V3 交付清单](DELIVERY-V3.md)
- [V3 变更记录](docs/CHANGELOG-V3.md)
- [V2 到 V3 迁移说明](docs/MIGRATION-V2-V3.md)
- [V3 验收标准与结果](docs/V3-ACCEPTANCE.md)
- [工程编码规范](docs/CODE-STYLE.md)
- [后续阶段路线图](docs/ROADMAP.md)
