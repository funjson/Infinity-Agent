# 阶段 2：Agent Runtime 与 Harness 状态

## 阶段目标

阶段 2 的目标不是接入真实模型，而是先建立可重复验证的 Agent 执行内核：

```text
Submission
  → Task Admission / Lease
  → SessionTask
  → Step Context Snapshot
  → Model Sampling
  → Tool Dispatch / Observation
  → Follow-up Sampling
  → Durable Terminal Outcome
```

这样真实模型接入后，模型行为与 Runtime 缺陷可以被分开定位。

## 已实现

### 任务编排

- 同一 Thread 单 Active Task；
- 全局并发限制和有界提交队列；
- Durable Task Lease 与 Heartbeat；
- START、STEER、INTERRUPT；
- 跨 JVM Steer；
- 非 Lease Owner 发起远端中断；
- 排队任务在等待执行容量时仍持续续租。

### Agent Harness

- `AgentHarness` 统一 Task/Turn/Thread 生命周期；
- `RegularSessionTask` 执行 Model/Tool 循环；
- 最大 Step 数；
- 模型可重试与不可重试错误分类；
- 单一终态控制；
- 中断模型可见标记；
- 恢复时未完成 Step 处理。

### Tool Runtime

- Tool Registry 和 Tool Catalog Snapshot；
- Tool 定义包含 Side Effect、Risk、Parallelism、Idempotency、Timeout；
- 并行安全工具使用共享许可；
- 排他工具使用独占许可；
- Tool Future 可并行完成，但结果按请求顺序回传；
- Tool 参数原样持久化，格式错误作为模型可见失败；
- Tool Dispatch Boundary；
- 终态 CAS，晚到成功不能覆盖 `UNKNOWN`；
- Fatal Tool 取消同批兄弟调用并关闭所有账本记录。

### 恢复与漂移

- 过期 Lease 扫描和 Recovery Claim；
- 幂等 `UNKNOWN` Tool 可重试；
- 非幂等 `UNKNOWN` Tool 进入 `RECONCILIATION_REQUIRED`；
- Workspace Revision 漂移阻止写 Tool；
- Tool Catalog Fingerprint 漂移阻止未完成 Step 重放；
- `INTERRUPTING` 任务在重启后直接完成为 `ABORTED`。

### MySQL

Flyway V2 增加：

```text
agent_task
agent_step
agent_transcript
agent_tool_execution
agent_input_queue
```

关键状态：

```text
Task: CREATED / QUEUED / RUNNING / INTERRUPTING / RECOVERING /
      RECONCILIATION_REQUIRED / COMPLETED / FAILED / ABORTED

Tool: PLANNED / RUNNING / SUCCEEDED / FAILED / ABORTED / UNKNOWN
```

## 离线验收结果

命令：

```bash
./scripts/verify-phase2.sh
```

结果：

```text
SOURCE POLICY PASSED
PHASE-2 ACCEPTANCE PASSED: 25 cases
PHASE-2 OFFLINE GATE PASSED
```

## 25 个验收 Case

| ID | Case | 验证重点 |
|---|---|---|
| P2-01 | basic model-tool-model loop | 基础 Agent 闭环与生命周期事件 |
| P2-02 | retryable model failure | 可重试模型错误 |
| P2-03 | model-visible tool error | Tool 业务错误回传模型 |
| P2-04 | malformed tool arguments remain model-visible | 非法 JSON 不击穿 Runtime |
| P2-05 | parallel-safe overlap and ordered results | 真并行与稳定结果顺序 |
| P2-06 | exclusive tool barrier | 排他 Tool 全局屏障 |
| P2-07 | same-turn steering | 当前 Turn 注入新输入 |
| P2-08 | cooperative interruption | 协作式取消 |
| P2-09 | workspace drift blocks mutation | Workspace 漂移阻止写操作 |
| P2-10 | idempotent crash recovery | 幂等 Tool 恢复重放 |
| P2-11 | non-idempotent recovery requires reconciliation | 非幂等 UNKNOWN 阻断 |
| P2-12 | tool-catalog drift blocks incomplete-step replay | Tool Catalog 漂移 |
| P2-13 | non-retryable model failure is terminal | 不可重试模型错误终结 |
| P2-14 | idempotent tool timeout is model-visible | Tool 超时回传模型 |
| P2-15 | duplicate tool call ids are rejected | Tool Call ID 唯一性 |
| P2-16 | scheduler admission applies bounded backpressure | 调度背压 |
| P2-17 | queued task lease stays live while waiting for capacity | 排队续租 |
| P2-18 | recovery claim carries an immediate live lease | 原子 Recovery Claim |
| P2-19 | tool gate wait does not consume handler timeout | 排队等待与执行超时分离 |
| P2-20 | fatal tool batch closes every sibling invocation | Fatal Batch 收敛 |
| P2-21 | forced cancellation has one durable terminal outcome | 强制中断单终态 |
| P2-22 | late tool completion cannot overwrite unknown outcome | 晚到结果 CAS 防护 |
| P2-23 | cross-instance submission steers active turn | 跨实例 Steer |
| P2-24 | remote interruption is observed by lease owner | 远端中断传播 |
| P2-25 | restart during interruption finalizes as aborted | 中断中重启恢复 |

## 尚待外部环境执行

当前交付包含测试源码和运行命令，但以下门禁依赖 Maven Central 与 Docker/MySQL：

```bash
./mvnw clean verify
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify
```

这些外部门禁通过前，不把 Spring Boot + MySQL 端到端集成标记为完全验收。
