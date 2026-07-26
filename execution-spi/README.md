# execution-spi

## 1. 模块职责

本模块定义 Agent Runtime 与独立执行 Worker 之间的稳定 Java 契约。它不启动进程、不访问 Docker、
不解析模型参数，也不决定审批结果。

Codex 参考语义是 `ToolOrchestrator`、`ToolRuntime`、`Sandboxable` 与 Unified Exec 的执行边界。
跨 JVM Worker、Docker 容器以及稳定 `executionId` 是 **Infinity 工程适配**。

## 2. 架构位置

```text
ToolCallRuntime
    ↓ Policy / Approval
tools-execution
    ↓ ExecutionGateway
独立 Worker
    ↓ sandbox-docker
Docker 容器
```

Runtime、工具模块和 Worker 共同依赖本模块，但本模块不反向依赖任何实现。

## 3. 核心流程

1. `tools-execution` 根据已经持久化的 Task attempt、Step 和 Tool Call identity 确定性派生
   `ExecutionIdentity.executionId`；该值不需要额外的数据表即可在恢复时重建。
2. Policy 和 Approval 完成后，工具通过 `ExecutionGateway.dispatch` 派发。
3. Worker 对 executionId 做幂等检查，返回 `ExecutionReceipt`。
4. Runtime 在调用 `AgentTool.execute` 前把 Tool Ledger 从 `PLANNED` 推进到 `RUNNING`。
   这是保守的派发边界：崩溃可能发生在真正到达 Worker 之前，此时恢复必须先用确定性
   executionId 查询/对账，不能猜测工具从未执行。
5. 调用方通过 `await`、`status` 和 `control` 等待、恢复或取消执行。
6. 补丁成功时返回经过 Worker 二次哈希校验的 `AppliedPatchDelta`。
7. 上层 Turn Diff 只能消费该已提交 Delta；不能在派发前把计划修改当作执行事实。

## 4. 核心类型

- `ExecutionGateway`：唯一执行边界，提供派发、状态查询、等待和控制。
- `ExecutionGatewayException`：把传输、沙箱拒绝、超时和未知结果归一为稳定失败类型。
- `ExecutionIdentity`：执行幂等键及 Thread、Turn、Task attempt、Step、Tool Call 关联关系；
  `taskAttempt` 来自持久化租约 fence，不表示 HTTP 或工具内部重试次数。
- `ExecutionKind`：区分结构化进程与补丁执行。
- `ExecutionRequest`：结构化进程与补丁请求共同实现的封闭执行请求接口。
- `ExecutionStatus`：区分已接收、运行中、成功、失败、取消和结果未知。
- `ExecutionControl`：定义协作式中断和强制终止控制动作。
- `ExecutionFailureKind`：描述参数、沙箱、传输、超时、取消和未知失败语义。
- `ProcessExecutionRequest`：不经过 Shell 的程序与参数数组。
- `PatchExecutionRequest`：已经解析的文件变化与原文件哈希。
- `PatchFileMutation`：保存一个补丁文件的原路径、新路径、旧哈希和目标内容。
- `PatchChangeKind`：区分新增、更新、删除和移动。
- `ExecutionReceipt`：Worker 已识别执行身份的派发凭据。
- `ExecutionStatusSnapshot`：恢复与对账使用的状态快照。
- `ExecutionResult`：终态、有界输出和精确补丁变化。
- `SandboxProfile`：独立于 Approval 的不可提升能力边界；固定不可变镜像摘要、非 root UID/GID、
  stdin/stdout 上限和资源权限共同参与指纹。
- `NetworkPolicy`：定义关闭网络或使用部署方白名单网络的技术边界。

## 5. 不变量

- 同一 executionId 不得启动第二次外部副作用。
- Approval 不得修改或绕过 `SandboxProfile`。
- 容器镜像只能使用 `repo@sha256:...` 或 `sha256:...` 的不可变身份；可变 tag 不得进入派发。
- 容器 UID/GID 由可信部署配置提供且必须非 root，并参与 Profile 指纹与 Worker 回执校验。
- 进程 stdin 和补丁协议载荷必须在容器启动前受到 `maximumInputBytes` 限制。
- 请求只携带逻辑 Workspace ID 与相对目录，不携带模型提供的宿主机绝对路径。
- `RUNNING` 表示 Runtime 已进入可能产生副作用的工具实现；即使 Worker 尚未返回回执，失联后
  也只能按 executionId 查询/对账或进入 `UNKNOWN`。
- `AppliedPatchDelta` 只能描述已经由 Worker 确认提交的变化；`exact=false` 时上层必须使本轮差异失效。
- stdout/stderr 仅在结果中保留有界预览，禁止写入结构化日志。

## 6. 扩展方式

新增 Kubernetes 或远程 RPC Worker 时实现 `ExecutionGateway`，不要在 Runtime 中增加基础设施分支。
新增执行类型时应先证明其与 Codex 工具语义的映射；仅为产品便利增加的类型必须标注为 Infinity 工程适配。

## 7. 测试

本模块只保存不可变契约。幂等派发、超时、输出排空、取消、Docker 参数和补丁二次校验由具体实现模块测试。
