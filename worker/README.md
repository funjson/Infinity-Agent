# worker

## 1. 模块职责

本模块是与 Control Plane 分离部署的 Spring Boot 4 执行 Worker。它登记逻辑 Workspace、复核
Sandbox Profile、认证内部请求，并把经过 Policy/Approval 的执行交给 `sandbox-docker`。

独立 Worker、共享 Token HTTP 协议和 Docker 部署是 **Infinity 工程适配**；它们承载 Codex
Tool Runtime、Sandbox 和 Unified Exec 的公开执行语义。

## 2. 进程边界

```text
Control Plane（不运行模型命令）
   ↓ 内部认证 HTTP
WorkerExecutionController
   ↓ 可信 Profile 复核
WorkerExecutionService
   ↓
DockerCliExecutionGateway
   ↓
不可信 Sandbox Container
```

## 3. 核心类型

- `InfinityWorkerApplication`：独立 Worker 启动入口。
- `WorkerConfiguration`：组装工作区注册表、可信 Profile、Docker Gateway 与认证组件。
- `WorkerProperties`：Worker、认证、工作区、沙箱、终态保留窗口与保护扫描预算配置。
- `WorkerWorkspaceRegistry`：逻辑 ID 到真实目录的唯一映射。
- `TrustedSandboxProfiles`：拒绝调用方提升镜像、网络和资源能力。
- `WorkerExecutionController`：进程、补丁、状态、结果和控制端点。
- `WorkerControlRequest`：只允许枚举化 INTERRUPT/TERMINATE 的控制请求。
- `WorkerErrorResponse`：不泄露宿主路径、Token 或原始工具内容的稳定错误响应。
- `WorkerExceptionHandler`：把认证、参数和执行网关异常映射为安全 HTTP 状态。
- `WorkerTokenVerifier`：常量时间内部 Token 校验。
- `WorkerAuthenticationException`：表示缺失或不匹配的内部认证，不携带 Token 原文。
- `WorkerExecutionService`：安全复核和结构化日志边界。

## 4. HTTP 协议

所有端点必须携带 `X-Infinity-Worker-Token`：

- `POST /internal/v1/executions/process`
- `POST /internal/v1/executions/patch`
- `GET /internal/v1/executions/{executionId}`
- `GET /internal/v1/executions/{executionId}/result`
- `POST /internal/v1/executions/{executionId}/control`

进程和补丁使用不同端点，避免依赖 JSON 多态类型提示。请求中的 Profile 必须与 Worker 本地同名
Profile 指纹完全一致。

## 5. 配置与启动

至少设置：

```text
INFINITY_WORKER_TOKEN（至少 24 字符）
INFINITY_WORKER_WORKSPACE_ROOT
INFINITY_WORKER_SANDBOX_IMAGE（`repo@sha256:...` 或 `sha256:...`）
INFINITY_WORKER_SANDBOX_UID / INFINITY_WORKER_SANDBOX_GID（非 root，且有 Workspace 所需权限）
```

然后执行：

```text
./mvnw -pl worker -am spring-boot:run
```

Worker 主机需要 Docker CLI 和连接 Docker Engine 的部署权限。Docker Socket 只能由可信 Worker
使用，绝不能挂载进不可信 Sandbox Container。

构建包含固定 Patch 入口的最小沙箱镜像：

```text
./mvnw -pl worker -am package
docker build \
  --build-arg SANDBOX_BASE_IMAGE=eclipse-temurin@sha256:<可信基础镜像摘要> \
  -f worker/src/main/docker/Dockerfile.sandbox \
  -t infinity-agent-sandbox:local \
  worker
docker image inspect --format '{{.Id}}' infinity-agent-sandbox:local
```

上述命令从仓库根目录执行。`worker/pom.xml` 把可执行 Jar 固定为
`worker/target/infinity-agent-worker.jar`，版本升级不会再破坏 Dockerfile。`SANDBOX_BASE_IMAGE` 没有
可变默认值，必须传入已经审核的 digest；最终 `docker image inspect` 返回的不可变 image ID 应同时
配置给 Control Plane 和 Worker。若使用仓库 digest，也可直接配置 `repo@sha256:...`。

Control Plane 的 `infinity.agent.execution.sandbox-profiles` 必须与本模块
`infinity.worker.sandbox-profiles` 使用相同 Profile ID 和全部字段。双方根据完整能力边界计算指纹；
镜像、网络、资源上限或环境变量白名单任一不一致都会在创建容器前失败关闭。Control Plane 只依赖
`execution-spi` 并通过 `WorkerHttpExecutionGateway` 调用本服务，不能直接依赖 `sandbox-docker`。

审批决定不会随 HTTP 请求发送给 Worker。Policy 与 Approval 在 Control Plane 的工具派发边界之前
完成，Worker 仍会独立复核逻辑 Workspace 和 Sandbox Profile；这保证批准操作不能提升沙箱能力。

## 6. 不变量

- 模型不能提供宿主机绝对路径、镜像、网络、资源限制或 Docker 参数。
- 内部 Token 不得进入日志、数据库响应或源码包。
- Profile 指纹不匹配必须在启动容器前拒绝。
- Profile 指纹必须覆盖不可变镜像身份、UID/GID、stdin/stdout 与全部资源边界。
- 同一 executionId 的请求体发生变化必须拒绝，而不是重新执行。
- HTTP 断开不自动取消容器；Control Plane 使用状态查询恢复。
- 中断与强制终止是不同动作，Harness 决定宽限期。

## 7. 当前限制

Worker 的 execution ledger 当前由 Docker 网关保存在进程内，且只保留最近配置数量的终态查询
窗口，避免长期运行内存泄漏。Worker 崩溃后，Control Plane 必须把尚未收口的执行标记为
`UNKNOWN`；终态窗口外也不能依赖 Worker 证明幂等。生产级跨重启幂等需要增加持久化账本和容器
重查，该能力不能由当前有界内存实现冒充。

## 8. 测试重点

- 空/错误 Token、Profile 提权和未知 Workspace 在 Docker 前失败。
- HTTP 重试同 executionId 不重复启动容器。
- Worker HTTP 断开后可通过状态端点恢复。
- SIGINT、强制终止、超时与 UNKNOWN 语义。
- 日志不包含 Token、命令、补丁、源码和 stdout/stderr。
