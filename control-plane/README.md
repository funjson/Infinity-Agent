# control-plane

## 1. 模块职责

该模块是 Infinity Agent 的 Spring Boot 4 可运行入口，负责依赖组装、HTTP API、配置绑定、启动恢复和 Logback 输出。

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
├── bootstrap     启动恢复
├── config        Spring Bean 和配置属性
├── context       仓库世界状态适配
├── workspace     Thread 工作区绑定
└── tool          阶段验收工具
```

## 4. 类说明

| 类 | 职责 |
|---|---|
| `InfinityAgentApplication` | Spring Boot 4 启动入口。 |
| `AgentRuntimeConfiguration` | 组装时钟、模型、工具目录、步骤工厂、模型运行时、工具运行时、Harness、Scheduler 和 Runtime。 |
| `InfinityAgentRuntimeProperties` | 绑定 `infinity.agent.runtime` 配置并校验并发、Lease、重试和步骤预算。 |
| `AgentFacade` | 为控制器提供创建 Thread、提交 Turn、查询任务、中断和恢复的应用服务。 |
| `ThreadController` | 提供 Thread 创建、查询、提交 Turn 和 Item 查询接口。 |
| `TaskController` | 提供 Task 查询和中断接口。 |
| `RuntimeController` | 提供 Runtime 恢复扫描等运维接口。 |
| `ApiExceptionHandler` | 把校验、资源不存在和准入错误映射为稳定 HTTP 响应，避免泄露内部异常。 |
| `ThreadNotFoundException` | Thread 不存在的应用异常。 |
| `TaskNotFoundException` | Task 不存在的应用异常。 |
| `RuntimeRecoveryStartup` | 应用启动后触发失效 Lease 恢复扫描。 |
| `EchoTool` | 使用 Jackson 3 `JsonMapper` 验证工具参数解析和模型可见错误。 |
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

`AgentRuntimeConfiguration` 直接注入 `JsonMapper`，`EchoTool` 使用 `tools.jackson.databind.JsonNode` 和 `tools.jackson.core.JacksonException`。主代码中禁止重新引入 Boot 3 时代的 `com.fasterxml.jackson.databind.ObjectMapper`。

## 6. 日志

- 业务日志统一通过 `InfinityLogger`；
- `logback-spring.xml` 定义控制台格式；
- MDC 输出 `traceId`、`agentThreadId`、`turnId`、`taskId`、`stepId` 和 `toolCallId`；
- Spring Boot Starter 提供 Logback 运行时后端。

## 7. 启动方式

```bash
docker compose up -d mysql
./mvnw -pl control-plane -am spring-boot:run
```

默认配置位于 `src/main/resources/application.yml`。

### 阶段三模型配置类型

| 类型 | 职责 |
|---|---|
| `InfinityModelProperties` | 绑定供应商启用状态、协议、基础地址、凭证和请求超时。 |
| `ModelGatewayConfiguration` | 组装 Fake、Responses 与 Chat Completions 网关，并创建统一路由。 |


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
