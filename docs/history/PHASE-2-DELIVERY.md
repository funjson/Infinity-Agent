# Infinity Agent 阶段 2 交付说明

## 版本

```text
产品：Infinity Agent（无限 Agent）
版本：0.2.0-SNAPSHOT
阶段：Agent Runtime 与执行 Harness
Java：21
数据库：MySQL 8.4
```

## 本阶段目标

本阶段不以真实模型接入为主，而是先建立可重复验收的 Runtime/Harness。目标是确保未来接入 OpenAI Responses、DeepSeek、GLM、Kimi 或本地模型时，任务编排、Tool 调用、中断和恢复语义不依赖某一家模型协议。

## 核心交付

- `SessionSubmissionLoop`：同一 Thread 的 START、STEER 与 INTERRUPT 分发；
- `AgentTaskScheduler`：并发准入、有界队列、Task Lease、Heartbeat 和远端中断；
- `AgentHarness`：Task/Turn/Thread 生命周期、终态竞争控制和中断标记；
- `RegularSessionTask`：Model → Tool → Observation 循环和 Steer 安全点；
- `StepContextFactory`：Turn、World State、Tool Catalog 快照及指纹；
- `ToolCallRuntime`：并行/排他栅栏、Tool Ledger、超时、取消和结果排序；
- `TaskRecoveryCoordinator`：过期 Lease 扫描、恢复 Claim、幂等重放和人工对账；
- `MySqlAgentStateStore`：Runtime 状态、Lease、Tool CAS 和恢复查询；
- `V2__create_runtime_harness.sql`：阶段 2 Runtime Schema；
- `RuntimeAcceptanceMain`：无需外部依赖的端到端 Runtime 验收 Harness。

## 核心不变量

1. 同一个 Thread 同一时刻最多有一个活动 Task Lease。
2. 每个 Tool Call 必须先写 `PLANNED`，跨过 Dispatch Boundary 后写 `RUNNING`。
3. 中断时，`PLANNED → ABORTED`，`RUNNING → UNKNOWN`。
4. Tool 终态使用 Compare-And-Set，晚到成功不能覆盖 `UNKNOWN`。
5. 非幂等 `UNKNOWN` Tool 不允许自动重放。
6. 并行安全工具共享读许可；排他工具获取写许可。
7. 工具可以并行完成，但 Observation 必须按模型调用顺序写回。
8. 每个 Task 只能产生一个持久化终态。
9. 恢复前必须校验 Step Snapshot、Workspace 和 Tool Catalog 漂移。
10. Runtime 只依赖内部 Model/Tool SPI。

## 离线验收

执行：

```bash
./scripts/verify-phase2.sh
```

交付时的实际结果：

```text
SOURCE POLICY PASSED
PHASE-2 ACCEPTANCE PASSED: 25 cases
PHASE-2 OFFLINE GATE PASSED
```

## 仍需在开发环境执行的门禁

当前交付环境未完成 Docker-backed MySQL 与完整 Maven 外部依赖验收。开发环境需要执行：

```bash
./mvnw clean verify
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify
```

正式进入下一阶段前，还应增加：

- MySQL 多连接 Lease 竞争测试；
- Control Plane 进程强杀恢复测试；
- MySQL Tool CAS 并发竞争测试；
- Spring Boot REST 与 MySQL 端到端测试。

## 下一阶段

下一阶段实现真实模型协议适配：

```text
OpenAiResponsesModelGateway
OpenAiChatCompletionsModelGateway
RoutingModelGateway
```

Runtime 继续只依赖内部 `ModelGateway`，不允许 OpenAI SDK 类型进入 `agent-runtime`。
