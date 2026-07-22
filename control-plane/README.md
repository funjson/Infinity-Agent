# control-plane

## 1. 模块职责

该模块是 Infinity Agent 的 Spring Boot 4 可运行入口，负责依赖组装、HTTP API、配置绑定、启动与周期恢复和 Logback 输出。

它不直接执行模型生成的 Shell 命令，也不实现 Runtime 状态机；所有执行逻辑必须通过 `agent-runtime`。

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
AgentRuntime / AgentTaskScheduler / AgentHarness
    │
    ▼
MySqlAgentStateStore
```

## 3. 包结构

```text
dev.infinityagent.controlplane
├── InfinityAgentApplication
├── api           REST 控制器和异常映射
├── api.error     稳定业务异常
├── application   应用服务边界
├── bootstrap     启动与周期恢复
├── config        Spring Bean 和配置属性
├── context       仓库世界状态适配
└── workspace     Thread 工作区绑定
```

## 4. 类说明

| 类 | 职责 |
|---|---|
| `InfinityAgentApplication` | Spring Boot 4 启动入口。 |
| `AgentRuntimeConfiguration` | 组装时钟、模型、工具目录、步骤工厂、模型运行时、工具运行时、Harness、Scheduler 和 Runtime。 |
| `InfinityAgentRuntimeProperties` | 绑定 `infinity.agent.runtime` 配置并校验并发、Lease、重试和步骤预算。 |
| `AgentFacade` | 提供创建 Thread、异步提交输入、查询、中断和恢复；提交时不重复查询 Thread，会话存在性由 Runtime 命令边界统一裁决。 |
| `ThreadController` | 提供 Thread 创建、查询、提交 Turn 和 Item 查询接口。 |
| `TaskController` | 提供 Task 查询和中断接口。 |
| `RuntimeController` | 提供 Runtime 恢复扫描等运维接口。 |
| `ApiExceptionHandler` | 把输入、模型、工作区、状态冲突、容量和意外异常映射为稳定 HTTP 响应，避免泄露正文或内部异常。 |
| `ModelNotRegisteredException` | 表示精确 `providerId + modelId` 未登记，不把供应商异常正文带入 HTTP 响应。 |
| `TaskNotFoundException` | Task 不存在的应用异常。 |
| `RuntimeRecoveryMonitor` | 启动时及运行期间周期扫描失效 Lease；这是 MySQL 多进程部署适配，不冒充 Codex 本地 Runtime 组件。 |
| `InfinityWorkspaceProperties` | 绑定逻辑工作区、真实根目录、项目指令后备文件名和全部读取预算。 |
| `WorkspaceConfiguration` | 组装工作区注册表、路径策略、指令加载器、文件服务、Git 服务和世界状态提供器。 |
| `RepositoryToolConfiguration` | 注册六个代码仓库只读 Agent Tool。 |
| `WorkspaceBindingService` | 校验创建 Thread 时选择的工作区和相对工作目录。 |
| `StoreBackedThreadWorkspaceResolver` | 从持久化 Thread 读取 `WorkspaceRef` 并解析为可信工作区。 |
| `RepositoryWorldStateProvider` | 把仓库上下文分区转换为 Runtime 世界状态快照。 |

## 5. Spring Boot 4 与 Jackson 3

V3 使用 Spring Boot 4 默认的 Jackson 3 API：

```java
import tools.jackson.databind.json.JsonMapper;
```

生产控制面只注册显式启用的真实模型供应商和当前阶段正式仓库工具。`model-fake` 与回显工具只用于模块测试，
不会作为生产 Bean 暴露。Spring Boot 4 代码统一使用 Jackson 3 的 `tools.jackson.*` 类型，禁止重新引入
Boot 3 时代的 `com.fasterxml.jackson.databind.ObjectMapper`。

控制面使用 `@Service`、`@Configuration`、`@Bean` 和 `@RestController` 表达 Spring 组件职责。
单构造器 Bean 采用 Spring 原生隐式构造器注入，不添加重复的 `@Autowired`，也不使用字段注入。
当前没有为了省略少量构造器而引入 Lombok；Domain/Runtime 的校验和依赖边界保持显式代码。

## 6. 日志

- 业务日志统一通过 `InfinityLogger`；
- `logback-spring.xml` 定义控制台格式；
- MDC 输出 `traceId`、`agentThreadId`、`turnId`、`taskId`、`stepId` 和 `toolCallId`；
- Spring Boot Starter 提供 Logback 运行时后端。

输入、模型、工作区、容量、状态冲突和意外错误分别使用 `infinity.agent.api.*` 结构化事件；
输入拒绝只记录错误码、`actual_chars` 和 `max_chars`，不得记录用户正文。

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

生产控制面只提供异步 `POST /api/v1/threads/{threadId}/turns`，并返回 202 `SubmissionReceipt`。
Start 与 Steer 共用 `RunTurnCommand`；控制面不提供阻塞式 `/turns:run`。`AgentRuntime.runTurn`
只保留给 Runtime 模块测试与嵌入式诊断。

`RunTurnCommand` 负责无副作用的输入不变量校验；Thread 存在性由 `AgentRuntime` 校验并以
`AgentThreadNotFoundException` 表达，控制面仅把它映射为 404。`AgentFacade` 不在调用
Runtime 前重复读取 Thread；真正创建新 Turn 时，Store 仍需在 Active Turn 事务中重新锁定
并校验 Thread，这属于并发裁决而不是重复参数校验。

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
