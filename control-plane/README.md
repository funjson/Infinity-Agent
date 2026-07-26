# control-plane

## 1. 模块职责

该模块是 Infinity Agent 的 Spring Boot 4 可运行入口，负责依赖组装、HTTP API、配置绑定、启动与周期恢复和 Logback 输出。

它不直接执行模型生成的 Shell 命令，也不实现 Runtime 状态机；所有执行逻辑必须通过 `agent-runtime`。

Spring Boot 4 已把 Flyway 自动配置拆分到 `spring-boot-starter-flyway`。控制面显式依赖该
Starter 与 `flyway-mysql`，确保 App Server 或 HTTP 模式首次连接空库时先执行全部 Migration，
再启动 Runtime Recovery、Outbox 和客户端请求处理；仅引入 `flyway-core` 不会注册自动迁移。

## 2. 架构位置

```text
HTTP Client
    │
    ▼
Controller
    │
    ▼
AgentFacade
    │
    ▼
AgentRuntime / GoalService / ThreadHistoryService / EventStream
    │
    ▼
MySqlAgentStateStore / MySqlRolloutStore / WorkerHttpExecutionGateway
                                                          │
                                                          ▼
                                              Independent Worker / Docker Sandbox
```

## 3. 包结构

```text
dev.infinityagent.controlplane
├── InfinityAgentApplication
├── approval      审批决定、幂等恢复调度与应用结果
├── api           REST 控制器和异常映射
├── api.error     稳定业务异常
├── application   应用服务边界
├── appserver     App Server 后端适配、事件桥接与 stdio 生命周期
├── bootstrap     启动与周期恢复
├── config        Spring Bean 和配置属性
├── context       仓库世界状态适配
├── execution     独立 Worker HTTP 执行网关
├── goal          Goal HTTP、内部上下文、usage 记账与 Idle continuation
├── history       canonical Thread history API 与装配
├── stream        持久化 Agent Item SSE 与 Outbox 唤醒
└── workspace     Thread 工作区绑定
```

## 4. 类说明

| 类 | 职责 |
|---|---|
| `InfinityAgentApplication` | Spring Boot 4 启动入口。 |
| `AgentRuntimeConfiguration` | 组装时钟、模型、工具目录、步骤工厂、模型运行时、工具运行时、Harness、Scheduler 和 Runtime。 |
| `InfinityAgentRuntimeProperties` | 绑定 `infinity.agent.runtime` 配置并校验并发、Lease、重试和步骤预算。 |
| `AgentFacade` | 提供创建 Thread、显式 START、带 expected Turn fence 的 STEER、查询、中断和恢复；两种输入分别构造 `RunTurnCommand` 与 `SteerTurnCommand`。 |
| `ThreadController` | 提供 Thread 创建、查询、START、显式 STEER 和 Item 查询接口。 |
| `TaskController` | 提供 Task 查询和中断接口。 |
| `RuntimeController` | 提供 Runtime 恢复扫描等运维接口。 |
| `ApiExceptionHandler` | 把输入、模型、工作区、状态冲突、容量和意外异常映射为稳定 HTTP 响应，避免泄露正文或内部异常。 |
| `ModelNotRegisteredException` | 表示精确 `providerId + modelId` 未登记，不把供应商异常正文带入 HTTP 响应。 |
| `TaskNotFoundException` | Task 不存在的应用异常。 |
| `RuntimeRecoveryMonitor` | 启动时及运行期间周期扫描失效 Lease；这是 MySQL 多进程部署适配，不冒充 Codex 本地 Runtime 组件。 |
| `InfinityWorkspaceProperties` | 绑定逻辑工作区、真实根目录、项目指令后备文件名和全部读取预算。 |
| `WorkspaceConfiguration` | 组装工作区注册表、路径策略、指令加载器、文件服务、Git 服务和世界状态提供器。 |
| `RepositoryToolConfiguration` | 注册六个代码仓库只读 Agent Tool。 |
| `ExecutionHarnessConfiguration` | 组装 Tool Policy、持久化 Approval、Worker HTTP 网关、`apply_patch` 与 `exec_process`；Worker 未显式启用时不注册写工具。 |
| `InfinityExecutionProperties` | 绑定审批模式、Worker 内部地址与凭证、执行轮询预算和由部署方审核的 Sandbox Profile。 |
| `WorkerHttpExecutionGateway` | 通过固定内部 HTTP 协议派发、查询、等待和中断 Worker 执行；不在控制面运行命令。 |
| `TurnDiffController` | 通过 `GET /api/v1/tasks/{taskId}/diff` 返回当前进程追踪的 Turn 差异可信状态，不用仓库 HEAD Diff 冒充本轮归属。 |
| `ApprovalController` | 查询待审批权限事实，原子提交批准、拒绝或取消决定，并返回任务恢复状态。 |
| `ApprovalApplicationService` | 协调审批决定端口与审批后任务恢复；拒绝作为模型可见 Tool Result 继续原 Task，取消直接收口。 |
| `ApprovalTaskResumer` | 在审批事务把 Task 推进到 `QUEUED` 后尝试本地调度；远端 Lease 或本地背压时保留持久化恢复语义。 |
| `ApprovalResumeDisposition` | 描述审批决定后本地调度、远端所有权、延期、终态或取消结果。 |
| `WorkspaceBindingService` | 校验创建 Thread 时选择的工作区和相对工作目录。 |
| `StoreBackedThreadWorkspaceResolver` | 从持久化 Thread 读取 `WorkspaceRef` 并解析为可信工作区。 |
| `RepositoryWorldStateProvider` | 把仓库上下文分区转换为 Runtime 世界状态快照。 |
| `ThreadHistoryConfiguration` | 使用基础设施 `ThreadRollbackStore` 注册纯 `ThreadHistoryService`。 |
| `ThreadHistoryController` | 提供 canonical history head 查询和按用户轮次数同步回滚。 |
| `ThreadHistoryExceptionHandler` | 把活动 Turn、陈旧 head 和不可用 history 映射为稳定 409。 |
| `EventStreamController` | 接收 `Last-Event-ID` 并打开支持断线续传的 Thread SSE。 |
| `DurableEventStreamService` | 从持久化 Agent Item 游标先回放、后轮询，只发送客户端安全投影。 |
| `OutboxDeliveryMonitor` | 把 MySQL Outbox 提交事实转换为本 JVM SSE 唤醒通知。 |
| `EventStreamConfiguration` | 注册 SSE 服务和 Outbox 后台分发器。 |
| `ThreadEventSignal` | 统一 Outbox 对 SSE 与 App Server 的提交后唤醒端口，不携带事件正文。 |
| `AppServerConfiguration` | 在显式启用时组装 App Server 后端、模型目录、事件桥和 stdio Runtime。 |
| `ControlPlaneAppServerBackend` | 把协议请求映射到 `AgentFacade` 与 `ApprovalApplicationService`，并把内部 `ModelInfo` 脱敏投影为客户端目录；不复制 Runtime 状态机。 |
| `AppServerEventBridge` | 把已提交 Item 唤醒与模型文本 delta 转发给当前连接；连接外不缓存正文。 |
| `AppServerRuntime` | 在 Spring 生命周期中阻塞运行单个 stdio 会话，并在 EOF 或关闭时释放资源。 |
| `GoalConfiguration` | 注册 Goal/Plan 服务、四个模型工具、revision fence、usage tracker、Turn Error Listener 与 continuation。 |
| `GoalController` | 提供显式 Goal 创建、查询、带 fence 的部分更新、清除和 Task Plan 查询。 |
| `GoalContinuationCoordinator` | objective 更新时 Steer 活动 Turn，并作为唯一 `TaskCompletionListener` 在 Thread Idle 时通过正常 START 继续 ACTIVE Goal；不再为同一实例创建重复监听 Bean。 |
| `GoalContextFragments` | 生成标记为 INTERNAL_CONTEXT 且携带 goalId/revision 的 Goal 上下文片段。 |
| `GoalExceptionHandler` | 把 Goal 不存在、revision 冲突和 Plan 冲突映射为稳定 HTTP 错误。 |
| `GoalUsageTrackerAdapter` | 按 Step 采样时的 Goal fence 记录模型用量，并在预算到达后向当前 Turn 写入确定性的内部上下文。 |
| `GoalTurnErrorListener` | 在错误终态提交后按采样时 goalId 幂等写入 BLOCKED/USAGE_LIMITED，普通 429 不冒充硬额度。 |
| `GoalTurnErrorReconciliation` | 区分无关失败、已停止和事实不足；事实不足时 continuation 必须失败关闭。 |
| `GoalWorldStateProvider` | 在仓库世界状态后追加当前 Goal 分区，使目标正文、状态和 revision 进入可恢复 Step 快照。 |
| `JacksonGoalToolArgumentCodec` | 使用 Jackson 3 严格校验 Goal/Plan 工具参数并编码模型可见结果，不接受未声明字段。 |
| `WorldStateGoalRevisionFenceResolver` | 从持久化 Step 世界状态恢复模型采样时看到的 goalId/revision，防止晚到工具修改新 Goal。 |
| `InfinityCompactionProperties` | 绑定自动压缩开关、阈值、保留尾部、模式和重试上限。 |
| `CompactionConfiguration` | 注册 Token 估算、压缩模型适配器和 Runtime 安全点压缩扩展。 |
| `LocalModelContextCompactor` | 使用当前 Provider 的普通模型请求生成结构化摘要；不冒充 Codex 远端 compact 协议。 |
| `InfinityMemoryProperties` | 绑定记忆开关、批量、租约、模型、摘要预算和后台并发上限。 |
| `MemoryConfiguration` | 注册两阶段 Memory Pipeline、模型适配器、读取工具和后台监控器。 |
| `BoundedMemoryExecutor` | 在虚拟线程执行器前施加固定许可，限制 Phase 1 同时提取数量。 |
| `CanonicalRolloutMemorySourceReader` | 从 canonical Rollout 读取有界来源并执行 Secret 脱敏。 |
| `GatewayMemoryModel` | 通过现有 `ModelGateway` 完成 Phase 1/2 结构化模型调用，不开放工具。 |
| `MemorySecretRedactor` | 在记忆候选进入模型前移除常见凭证模式。 |
| `MemoryTaskCompletionListener` | 只把成功根 Task 入队为记忆候选，扩展失败不反转 Task 终态。 |
| `MemoryPipelineMonitor` | 定时触发有界提取和全局整合，不占用 Runtime Scheduler。 |
| `MemoryWorldStateProvider` | 仅把紧凑记忆路由摘要作为不可信历史分区注入世界状态。 |
| `JacksonMemoryToolArgumentCodec` | 严格解析 `search_memory/read_memory` 参数和结果。 |
| `InfinitySkillProperties` | 绑定 Skill 开关、发现根目录与正文读取预算。 |
| `SkillConfiguration` | 发现 Skill 元数据并注册显式 `read_skill` 工具。 |
| `SkillWorldStateProvider` | 只注入 Skill 名称、说明和稳定来源，不预载 `SKILL.md` 正文。 |
| `JacksonSkillToolCodec` | 严格解析 Skill 读取参数与模型可见结果。 |
| `JacksonToolSearchCodec` | 编解码大规模延迟工具检索参数和命中元数据。 |
| `ContextSourceConfiguration` | 把真实 Web/RAG/知识源实现注册为延迟 `AgentToolSource`；无 Provider 时不造假工具。 |
| `JacksonContextSourceResultCodec` | 编解码 Context Source 查询和带 citation 的不可信结果。 |
| `InfinityMcpProperties` | 绑定 MCP 服务器地址、凭证环境引用、超时和管理员风险契约。 |
| `McpConfiguration` | 只为显式启用的服务器建立并初始化 Streamable HTTP MCP Client。 |
| `JacksonMcpJsonCodec` | 在 MCP Map/Content 与内部 JSON 文本之间转换。 |

## 5. Spring Boot 4 与 Jackson 3

V3 使用 Spring Boot 4 默认的 Jackson 3 API：

```java
import tools.jackson.databind.json.JsonMapper;
```

生产控制面只注册显式启用的真实模型供应商和当前阶段正式仓库工具。`model-fake` 与回显工具只用于模块测试，
不会作为生产 Bean 暴露。Spring Boot 4 代码统一使用 Jackson 3 的 `tools.jackson.*` 类型，禁止重新引入
Boot 3 时代的 `com.fasterxml.jackson.databind.ObjectMapper`。

控制面使用 `@Service`、`@Configuration`、`@Bean` 和 `@RestController` 表达 Spring 组件职责。

## App Server 本地模式

Windows 客户端以以下参数启动同一个控制面可执行 Jar：

```text
--infinity.app-server.enabled=true
--spring.main.web-application-type=none
--spring.main.banner-mode=off
```

该模式占用 stdin/stdout 运行 JSONL，并使用 `logback-app-server.xml` 把日志固定到 stderr
和 `INFINITY_APP_LOG_DIR` 指定的 UTF-8 滚动文件。单文件上限 8 MB、总量上限 64 MB、
最多保留 7 天；stdout 始终只承载协议。
`AppServerRuntime` 阻塞读取协议；现有 Runtime Scheduler 继续执行长任务，不创建第二套业务
执行器。EOF 或 shutdown 后关闭 Spring 容器，数据库连接池、Outbox、治理监视器和 Runtime
资源都通过原生命周期释放。

App Server 当前是本机单租户 stdio 边界，不能直接暴露到网络，也不能在可信认证网关之外
使用租户 Header。

## 阶段 11：Subagent 与 Review

| 类型 | 职责 |
|---|---|
| `InfinityCollaborationProperties` | 配置根树总量、深度、执行并发和受信任 Worktree 根目录。 |
| `CollaborationConfiguration` | 注册协作工具、AgentControl、Runtime/Workspace 适配器和启动恢复。 |
| `JacksonCollaborationToolCodec` | 使用 Jackson 3 编解码协作工具参数与结果。 |
| `GitWorktreeSubagentWorkspace` | 使用固定 Git 参数供应独立 Worktree，并在重启后恢复动态注册。 |
| `ControlPlaneSubagentRuntime` | 把子代理映射为完整 Thread、Turn、Steer 和 Agent Runtime。 |
| `MailboxWorldStateProvider` | 把目标 Agent 未消费 Mailbox 作为有界低信任世界状态注入。 |

协作能力默认关闭。启用后模型只获得 Codex v2 的六个 subagent 工具。`send_message` 不启动
空闲 Agent，`followup_task` 才根据活动状态选择 Steer 或新 Turn。Worktree 供应是
**Infinity 工程适配**。

`AgentFacade.submitReview` 和 `ThreadController` 的 review 入口创建 `TaskKind.REVIEW`；
`AgentRuntimeConfiguration` 注册 `ReviewSessionTask`。Review 只看到只读、非协作工具。

## 阶段 12：生产治理与观测

| 类型 | 职责 |
|---|---|
| `InfinityGovernanceProperties` | 绑定默认租户限制、模型价格、发布要求和租户 Header。 |
| `ProductionGovernanceConfiguration` | 组装生产治理、用量监听、Secret Broker 和租户过滤器。 |
| `TenantContextFilter` | 在同步 HTTP 请求范围建立已认证租户上下文并在退出时清理。 |
| `MicrometerRuntimeTelemetry` | 把 Runtime 模型 attempt 映射为不含敏感正文的 Observation。 |
| `GovernanceDeadlineMonitor` | 低频扫描治理截止时间，并通过正常 Runtime 中断收口超时 Task。 |

`TenantContextFilter` 只有在显式配置后才信任 Header；生产部署必须由上游认证网关校验并覆盖
该 Header。后台任务、恢复和模型用量从持久化 `AgentThread.tenantRef` 读取租户，不能依赖
线程本地变量。

控制面只记录 provider、model、状态、耗时和 Token 数，不把 Prompt、源码、工具参数、输出、
Secret 或供应商完整异常写入 Logback/OTLP。

`maximum-task-duration` 不是仅用于回收配额的过期时间。`GovernanceDeadlineMonitor` 发现过期
Task 后调用 `AgentRuntime.interruptTask`，让 Harness 继续执行取消宽限期、Tool UNKNOWN 和
单一终态；确认 Task 终结后才释放治理租约。监视器使用一个固定低频平台线程，不为每个 Task
创建定时 Future。
单构造器 Bean 采用 Spring 原生隐式构造器注入，不添加重复的 `@Autowired`，也不使用字段注入。
当前没有为了省略少量构造器而引入 Lombok；Domain/Runtime 的校验和依赖边界保持显式代码。

## 6. 日志

- 业务日志统一通过 `InfinityLogger`；
- `logback-spring.xml` 定义控制台格式；
- MDC 输出 `traceId`、`agentThreadId`、`turnId`、`taskId`、`stepId` 和 `toolCallId`；
- Spring Boot Starter 提供 Logback 运行时后端。

输入、模型、工作区、容量、状态冲突和意外错误分别使用 `infinity.agent.api.*` 结构化事件；
输入拒绝只记录错误码、`actual_chars` 和 `max_chars`，不得记录用户正文。

Goal 日志使用 `infinity.agent.goal.*`，只记录 goalId、revision、状态、Turn 标识和稳定跳过原因；
objective 正文、Plan step 和工具参数不得进入日志。

```text
infinity.agent.goal.created
infinity.agent.goal.status_updated
infinity.agent.goal.cleared
infinity.agent.goal.control_plane_updated
infinity.agent.goal.usage_recorded
infinity.agent.goal.usage_accounting_failed
infinity.agent.goal.write_conflict
infinity.agent.goal.objective_steered
infinity.agent.goal.objective_steer_skipped
infinity.agent.goal.objective_steer_failed
infinity.agent.goal.continuation_started
infinity.agent.goal.continuation_skipped
infinity.agent.goal.continuation_failed
```

History 回滚日志只记录 Thread、轮次数、marker sequence、修订号或稳定失败分类，不记录被隐藏的
Prompt、Transcript 或 Rollout 载荷。
SSE 断线只记录最后成功发送的安全 Item sequence。

审批与执行链使用 `infinity.agent.approval.*`、`infinity.agent.execution.*` 和
`infinity.agent.turn_diff.*`。事件只记录身份、状态、稳定原因和计数；审批原始参数、补丁正文、
进程输出与 Worker Token 均不得进入日志。

## 7. 启动方式

```bash
docker compose up -d mysql
export INFINITY_MODEL_DEEPSEEK_ENABLED=true
./mvnw -pl control-plane -am spring-boot:run
```

PowerShell 使用 `$env:INFINITY_MODEL_DEEPSEEK_ENABLED = "true"` 设置同一变量。

默认配置位于 `src/main/resources/application.yml`。生产入口不会自动回退到 Fake 模型，
启动时必须显式启用至少一个真实供应商，并通过环境变量提供相应凭证。

### 阶段三模型配置类型

| 类型 | 职责 |
|---|---|
| `InfinityModelProperties` | 绑定供应商启用状态、协议、基础地址、凭证、请求超时和流式端点开关。未配置 `streaming` 时默认启用。 |
| `ModelGatewayConfiguration` | 组装显式启用的 Responses 与 Chat Completions 网关，并创建同时支持同步调用与 `openStream` 的统一路由。 |

启用 Provider 时必须显式登记 `model-id` 及其能力；`AgentFacade` 在解析工作区或写入 Thread 前按
`providerId + modelId` 精确校验，不允许仅通过 Provider 存在性放行未登记模型。
`ModelProviderCatalog` 只服务供应商发现或诊断，不是授权边界。Provider 连接与
`ModelInfo/ModelCapabilities` 分离。每个启用模型还必须显式配置 `base-instructions`，控制面不提供
框架内置默认 Prompt；Turn 快照冻结基础指令正文，指纹只包含正文 SHA-256 和不含凭证的协议、路由与能力语义。

`InfinityModelProperties.ProviderProperties#toString()` 和 `OpenAiProviderConfig#toString()` 都必须脱敏 API Key；
`InfinityModelProperties.ModelProperties#toString()` 必须脱敏基础指令；不得将 Prompt、供应商凭证或原始响应写入日志、Transcript 或配置指纹。

供应商流式模式通过下列环境变量分别控制，默认值均为 `true`：

```text
OPENAI_STREAMING
DEEPSEEK_STREAMING
GLM_STREAMING
KIMI_STREAMING
VLLM_STREAMING
```

Chat 兼容端点是否接受 `stream_options.include_usage` 不能通过供应商名称猜测，必须使用
经过真实协议验证的显式 Wire Profile 开关：

```text
DEEPSEEK_STREAM_USAGE_PARAMETER
GLM_STREAM_USAGE_PARAMETER
KIMI_STREAM_USAGE_PARAMETER
```

默认均为 `false`；未开启时流式 Token Usage 允许为未知值，不发送可能被兼容端点拒绝的扩展字段。

`streaming=false` 只切换供应商传输方式，不创建第二套 Runtime 状态机；同步 `ModelStep` 会由
`ModelGateway` 默认桥接为权威完成项与采样终态。流式模式参与不含凭证的 Provider Route 指纹，
因而旧 Task 恢复时如果该模式变化，会由模型配置漂移门禁阻断，而不是静默改变执行契约。

当前控制面会在内部消费真实供应商流，但尚未向 HTTP 客户端暴露模型 delta SSE。默认
`ModelInvocationRuntime` 使用空观察器；后续客户端事件转发必须显式注入 `ModelStreamObserver`，
且观察器失败不能影响模型采样、重试或持久化事实。

这里的“模型 delta SSE”与 `/api/v1/threads/{threadId}/events` 不同。后者只发送已经持久化、
脱敏的 `AgentItem`，不发送供应商文本 delta、工具参数 delta、canonical Rollout 或工具正文。

例如 DeepSeek 的模型登记必须同时提供：

```text
INFINITY_MODEL_DEEPSEEK_ENABLED=true
DEEPSEEK_API_KEY=...
DEEPSEEK_BASE_INSTRUCTIONS=由部署方审核的可信基础指令
```

启用模型但缺少基础指令时，Spring Boot 在网关装配阶段失败关闭。环境变量正文不得进入日志、测试报告或源码包。


## 8. 阶段四工作区配置

```yaml
infinity:
  agent:
    workspace:
      default-id: default
      definitions:
        default:
          root: ${INFINITY_WORKSPACE_ROOT:.}
          default-working-directory: ${INFINITY_WORKSPACE_CWD:.}
```

HTTP 创建 Thread 时可以提供 `workspaceId` 和 `workingDirectory`。控制面只保存逻辑 `WorkspaceRef`，真实绝对路径只存在于 `WorkspaceRegistry`，不会进入领域对象、Transcript 或模型上下文。

## 9. HTTP 输入协议

生产控制面把 START 与 STEER 表达为两个显式入口；两者都返回 202 `SubmissionReceipt`，但不会
根据“是否存在活动 Turn”在服务端静默互换语义：

```text
POST /api/v1/threads/{threadId}/turns
POST /api/v1/threads/{threadId}/turns/{expectedTurnId}/steer
```

START 构造 `RunTurnCommand` 并要求当前没有活动 Turn；STEER 构造独立的 `SteerTurnCommand`，要求
调用方提供自己观察到的 `expectedTurnId`，还可以携带稳定 `messageId` 作为输入幂等标识。活动 Turn
已经切换或结束时，Runtime 拒绝陈旧 STEER，而不是把输入误建成新 Turn。控制面不提供阻塞式
`/turns:run`；`AgentRuntime.runTurn` 只保留给 Runtime 模块测试与嵌入式诊断。

`RunTurnCommand` 与 `SteerTurnCommand` 分别负责无副作用的输入不变量校验；Thread 存在性由 `AgentRuntime` 校验并以
`AgentThreadNotFoundException` 表达，控制面仅把它映射为 404。`AgentFacade` 不在调用
Runtime 前重复读取 Thread；真正创建新 Turn 时，Store 仍需在 Active Turn 事务中重新锁定
并校验 Thread，这属于并发裁决而不是重复参数校验。

用户从 HTTP 提交的正文始终标记为 `USER`。Goal continuation、预算边界和 objective 更新等 Runtime
内部接力使用 `INTERNAL_CONTEXT`，但不会开放成允许客户端伪造的请求字段；两类输入进入同一持久化
Inbox，并只在模型采样安全点被吸收。

空白或缺失输入返回 Infinity 工程适配码 `input_required`；超过 `1 << 20` 个 Unicode code point
返回 Codex 公开号 `input_too_large`，响应只包含 `actual_chars` 与 `max_chars`。请求 DTO、领域对象与 MySQL 列共同限制：
`providerId=100`、`modelId=200`、`workspaceId=100`、`workingDirectory=1024`。

文件读取使用两个独立预算：

```yaml
limits:
  max-file-read-bytes: 65536
  max-file-scan-bytes: 16777216
  max-file-read-lines: 400
```

`max-file-read-bytes` 限制进入模型上下文的正文，`max-file-scan-bytes` 限制为定位
`startLine` 从文件头部进行的有界扫描。二者不能互相嵌套或合并，否则大文件后部读取会失效，
或者定位成本失去系统上限。`InfinityWorkspacePropertiesTest` 会从正式 `application.yml`
执行 Spring Boot 4 配置绑定，防止 YAML 缩进错误绕过这些边界。

### 9.1 Goal 控制面与模型工具

`GoalConfiguration` 注册 `create_goal`、`get_goal`、`update_goal` 和 `update_plan`。与 Codex
当前工具契约一致，create_goal 的“仅在用户或系统显式请求时调用”由模型可见工具描述和
开发者指令约束；控制面不增加 Prompt 关键词分类器或可信来源 Authorizer。POST Goal API
本身就是一个显式外部操作入口。

```text
POST   /api/v1/threads/{threadId}/goal
GET    /api/v1/threads/{threadId}/goal
PATCH  /api/v1/threads/{threadId}/goal
DELETE /api/v1/threads/{threadId}/goal/{goalId}/{revision}
GET    /api/v1/tasks/{taskId}/plan
```

PATCH 必须携带旧 `goalId + revision`，并至少提交 `objective`、`status` 或 `tokenBudget` 之一；
省略字段保持不变，无 Goal 时不会隐式创建。objective 发生变化且结果仍为 ACTIVE 时，协调器
重新读取当前 Goal fence，先用 expected Turn fencing 投递 `INTERNAL_CONTEXT` Steer，再尝试
Idle continuation。活动 Turn 已结束时不会把旧上下文漂移到后续 Turn，而是通过正常 START
条件写接力。

Goal 状态与 Codex Goal Extension 的公开语义对齐为 `ACTIVE`、`PAUSED`、`BLOCKED`、
`USAGE_LIMITED`、`BUDGET_LIMITED` 和 `COMPLETE`。Plan 是 Task 级进度快照，不是任务已经完成的
contract，也不会单独驱动 Harness 终止。每次模型采样结束后，`GoalUsageTrackerAdapter` 使用该
Step 快照中的 goalId/revision fence 原子累计 Token 与耗时；Goal 在采样期间已经替换或结束时，
晚到用量不能写入新 Goal。

达到显式 Token 预算后，Goal 转为 `BUDGET_LIMITED`，并用确定性 messageId 向当前活动 Turn 的
持久化 Inbox 写入 `INTERNAL_CONTEXT`。Runtime 在下一个安全采样点吸收该提示，因此不会把预算状态
伪装成用户输入，也不会依靠 Prompt 关键词做意图识别。Task 结束、应用启动恢复或显式创建/更新
ACTIVE Goal 时，`GoalContinuationCoordinator` 会重新读取持久化 Goal；只有 Thread Idle 时才走
正常 START，活动 Turn 存在时由条件写安全跳过。

终止性 Turn Error 由 `GoalTurnErrorListener` 在 Harness 已提交失败终态后处理。明确的供应商硬额度
结构化错误写入 `USAGE_LIMITED`，其他不可重试或重试耗尽错误写入 `BLOCKED`；用户取消、审批等待
和普通可重试 429 不走该映射。Listener 使用最后一个 Step 中的 goalId 作为身份栅栏，不能阻塞后来
替换的新 Goal。

应用重启时，协调器会先从最新 FAILED Task、持久化 ERROR Item 和最后一个 Step 的 Goal fence
重建 Listener 补偿事实。`GoalTurnErrorReconciliation` 明确区分三种结果：

- `NOT_APPLICABLE`：没有待补偿的失败 Turn，可以继续评估 ACTIVE Goal；
- `STOPPED`：失败 Turn 已把同一 Goal 停止，本轮不再 continuation；
- `INDETERMINATE`：缺少 ERROR Item 或 Goal fence，身份无法证明，按失败关闭原则禁止自动续跑。

这个三态结果避免把“没有足够证据完成补偿”误当成“没有失败需要补偿”。Infinity 当前在第一个
Step 固定 Goal fence；Codex Goal Extension 在 Turn start 建立 active-goal accounting 身份，因此
首 Step 之前失败的精确归属仍是已记录的工程差异。

## 10. Thread History API

读取 optimistic fencing head：

```http
GET /api/v1/threads/{threadId}/history/head
```

同步提交按用户轮次回滚：

```http
POST /api/v1/threads/{threadId}/history/rollback
Content-Type: application/json

{
  "numTurns": 2,
  "expectedHeadSequence": 42,
  "eventId": "客户端跨重试保持稳定的 UUID"
}
```

回滚只改变后续模型可见历史，不删除 canonical Rollout，也不撤销文件修改、命令、网络请求或
其他工具副作用。`expectedHeadSequence` 防止客户端依据陈旧历史裁剪错误边界，`eventId` 提供请求
幂等。活动 Turn、陈旧 head 或 Legacy/不可用 history 返回稳定 409；Thread 不存在仍由统一异常
处理返回 404。当前 MySQL 回滚事务会原子追加 rollback marker、模型可见历史裁剪事实、
`HISTORY_ROLLED_BACK` Agent Item 与 Outbox 事件。同步 HTTP 响应确认事务结果；SSE 客户端则可通过
持久化 Item sequence 回放同一安全投影，即使即时 Outbox 唤醒丢失也不会丢失回滚事件。

## 11. 持久化事件流

```http
GET /api/v1/threads/{threadId}/events
Last-Event-ID: 123
Accept: text/event-stream
```

SSE 是 Infinity 面向 HTTP 客户端的工程适配；Codex App Server 公开协议使用 JSON-RPC 通知。
连接只读取持久化 `AgentItem.sequence`，先补发游标后的事实，再通过 Outbox 通知和定时轮询降低延迟。
Outbox 通知不是事实来源，丢失通知或切换 JVM 不会丢失已提交 Item。模型 delta 和工具正文不进入
该事件流。

## 12. 阶段五受控执行与审批

阶段五把 Codex 的 Tool Orchestrator 语义映射为以下调用链：

```text
Model Tool Call
    ↓
ToolAuthorizationRuntime
    ↓
ToolAuthorizationPlanner（解析真实路径、程序和权限）
    ↓
ToolPolicyEngine
    ├── DENY → 模型可见 Tool Result
    ├── ASK  → MySQL Approval + WAITING_APPROVAL
    └── ALLOW
             ↓
apply_patch / exec_process
             ↓
ExecutionGateway
             ↓ 内部 HTTP
Independent Worker
             ↓
Docker Sandbox
```

Approval 和 Sandbox 是两条独立边界。审批通过只允许原请求继续跨过派发边界，不能更换镜像、
UID/GID、开放网络、扩大输入输出/资源预算或增加环境变量。全部字段参与 Profile 指纹和 Worker
回执复核。Control Plane 不依赖 `sandbox-docker`；Docker 实现只存在于独立 `worker` 进程。

真实执行默认关闭。部署方至少需要为 Control Plane 与 Worker 配置同名、同内容的
`workspace-write` Profile，并提供同一内部 Token：

```yaml
infinity:
  agent:
    execution:
      approval-mode: ON_REQUEST
      worker:
        enabled: true
        base-uri: http://127.0.0.1:8091
        authentication-token: ${INFINITY_WORKER_TOKEN}
        connect-timeout: 5s
        request-timeout: 15s
        poll-interval: 100ms
        maximum-response-bytes: 16777216
      process-profile-id: workspace-write
      patch-profile-id: workspace-write
      sandbox-profiles:
        workspace-write:
          container-image: sha256:<64位不可变镜像ID>
          run-as-user-id: 1000
          run-as-group-id: 1000
          workspace-writable: true
          root-filesystem-read-only: true
          network-policy: NONE
          pid-limit: 256
          memory-bytes: 1073741824
          cpu-limit: 2.0
          temporary-storage-bytes: 268435456
          maximum-input-bytes: 1048576
          maximum-output-bytes: 1048576
          allowed-environment-variables: []
```

`container-image` 不接受可变 tag，只允许 `repo@sha256:...` 或 `sha256:...`。UID/GID 必须由部署方
审核并与宿主 Workspace 权限匹配，且不得为 root；通用固定 UID 无法保证 bind mount 可写。

控制面通过以下 API 完成人工闭环：

```text
GET  /api/v1/approvals/{requestId}
POST /api/v1/approvals/{requestId}/decision
```

批准和拒绝会在同一数据库事务中把原 Task 恢复为 `QUEUED`，随后
`ApprovalTaskResumer` 尝试提交当前调度器；其他节点已持有 Lease 或本地发生背压时，周期恢复扫描
继续处理该持久化任务。拒绝会由恢复后的 `ToolAuthorizationRuntime` 转成模型可见错误，允许模型调整
方案；取消则直接终结当前 Turn，不会重新调度。

审批响应只展示工具名称、权限类别、动作、资源和经工具生成的用户摘要，不返回原始参数、补丁正文、
标准输入或 Secret。`decidedBy` 是上游认证系统传入的审计标识，生产部署必须保护审批 API；该字段本身
不是身份认证机制。当前只接受 `CALL` 范围；虽然领域枚举保留 Codex 风格的 Turn/Session 范围，Runtime
尚未实现按审批键复用决定，因此控制面会失败关闭而不会伪装成更宽授权已经生效。

### 13.1 Turn Diff 查询

```http
GET /api/v1/tasks/{taskId}/diff
```

该接口返回 `TurnDiffSnapshot`，其 `state` 有三种明确语义：

- `EMPTY`：当前追踪器尚未得到可展示的精确净变化；
- `EXACT`：只根据 Worker 已确认的精确 `apply_patch` Delta 聚合出本轮差异；
- `INVALIDATED`：出现 `exec_process`、非精确 Patch Delta 或其他无法逐文件证明的写入，旧差异已清除。

`INVALIDATED` 不会退回仓库 HEAD Diff，因为 HEAD Diff 可能混入用户或其他 Task 的修改。当前
`TurnDiffTracker` 是 Control Plane 进程内实时状态，尚未持久化源码正文；进程重启、任务迁移或完成后
的长期查询不能被描述为已经支持。后续若持久化，只能保存经审计的精确 Delta 或内容寻址产物，不能
通过重扫共享工作区猜测本轮归属。
