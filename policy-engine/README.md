# policy-engine

## 1. 模块职责

该模块负责在工具跨过真实派发边界之前，根据工具的静态声明、实际参数解析结果、精确权限和审批模式作出以下一种决定：

```text
ALLOW  允许 Runtime 继续进入 Sandbox 派发
DENY   拒绝调用，并向模型返回稳定的策略错误
ASK    持久化审批请求，释放执行资源并等待外部决定
```

该模块不执行工具、不操作 Docker、不修改任务状态，也不负责扩大 Sandbox 权限。

## 2. Codex 对齐与 Infinity 工程适配

Codex 公开源码把工具执行拆为审批判断、Sandbox 选择和工具运行三个独立阶段；审批结果不会绕过 Sandbox。Infinity Agent 对应关系如下：

| Codex 公开概念 | Infinity Agent 类型 | 说明 |
|---|---|---|
| `ExecApprovalRequirement` | `PolicyDecision` | 表达跳过审批、禁止或需要审批。 |
| `Approvable` | `ToolPolicyEngine` 与工具参数分析器 | 工具先解析真实参数和权限，再进入统一策略判断。 |
| Approval key | `ApprovalKey` | 支持路径级、命令级或外部资源级审批匹配。 |
| Server request approval | `ApprovalRequestPort`、`ApprovalDecisionPort` | Runtime 已通过控制面向用户发起请求并接收决定。 |
| Sandbox policy | 不属于本模块 | Sandbox 是独立技术边界，批准不能将其关闭。 |

Codex 本地实现不依赖 Infinity Agent 的 MySQL 状态机。将审批请求、Task Attempt 围栏以及
`WAITING_APPROVAL` 状态放入同一数据库事务，是为 Java 多进程部署增加的 **Infinity 工程适配**。

## 3. 包结构

```text
dev.infinityagent.policy
├── ApprovalMode                 审批模式
├── ToolPolicyEngine             动态策略端口
├── DefaultToolPolicyEngine      保守默认实现
├── authorization
│   ├── ToolAuthorizationRequest 参数解析后的授权事实
│   ├── ToolAuthorizationPlanner 工具参数动态授权规划端口
│   ├── RequestedPermission      精确资源权限
│   └── PermissionKind           权限类型
├── decision
│   ├── PolicyDecision           封闭决定接口
│   ├── AllowDecision
│   ├── DenyDecision
│   └── AskDecision
└── approval
    ├── ApprovalKey              可缓存的精确授权键
    ├── ApprovalRequirement      ASK 所需的权限和展示信息
    ├── ApprovalRequest          持久化待审批事实
    ├── ApprovalDecision         用户决定
    ├── ApprovalOutcome          批准、拒绝或取消结果
    ├── ApprovalScope            单次调用、Turn 或 Session 范围；当前生产只接受单次调用
    ├── ApprovalDecisionStatus   原子写入结果分类
    ├── ApprovalDecisionResult   决定写入后的稳定返回
    ├── ApprovalRequestPort      请求持久化端口
    └── ApprovalDecisionPort     原子决定端口
```

## 4. 核心流程

```text
模型产生 Tool Call
        ↓
工具参数解析器验证 JSON、路径、命令或网络目标
        ↓
生成 effectiveRisk、RequestedPermission、ApprovalKey
        ↓
ToolPolicyEngine.evaluate
        ├── ALLOW → Runtime 继续选择 Sandbox 并派发
        ├── DENY  → 形成模型可见 Tool Result，不派发
        └── ASK   → 原子保存 ApprovalRequest 与 WAITING_APPROVAL
                           ↓
                    用户提交 ApprovalDecision
                           ↓
                    尝试幂等恢复同一 Task Attempt
```

策略引擎不直接解析任意厂商 JSON。每个工具最了解自身参数语义，应先把不可信参数归一化为精确权限；策略层只对已经校验的授权事实作决定。

### 核心类型

| 类型 | 职责 |
|---|---|
| `ApprovalMode` | 定义 UNTRUSTED、ON_REQUEST 和 NEVER 三种审批模式。 |
| `ToolAuthorizationRequest` | 保存工具解析后的有效风险、副作用、精确权限与审批键。 |
| `PermissionKind` | 区分文件读取/写入、进程、网络、外部系统和宿主能力。 |
| `RequestedPermission` | 表示已经规范化且可比较的单项资源权限。 |
| `AllowDecision` | 表示策略允许跨过授权边界。 |
| `AskDecision` | 表示必须持久化审批并暂停当前 Task。 |
| `DenyDecision` | 表示拒绝派发并向模型返回稳定失败。 |
| `ApprovalRequirement` | 保存 ASK 决策需要展示和绑定的权限事实。 |
| `ApprovalRequest` | 保存尚未决定的持久化审批请求及 Task attempt fence。 |
| `ApprovalDecision` | 用户对精确请求作出的批准、拒绝或取消命令。 |
| `ApprovalOutcome` | 区分 APPROVE、DECLINE 和 CANCEL。 |
| `ApprovalScope` | 描述授权作用域；当前生产只接受单次 CALL。 |
| `ApprovalDecisionStatus` | 区分首次决定、幂等重复、冲突和失去 Task fence。 |
| `ApprovalDecisionResult` | 返回审批写入状态和后续恢复所需的稳定关联。 |

## 5. 默认策略

`DefaultToolPolicyEngine` 提供三个模式：

| 模式 | 行为 |
|---|---|
| `UNTRUSTED` | 只自动允许 LOW 风险只读操作，其他操作请求审批。 |
| `ON_REQUEST` | 允许受控基线操作；动态分析要求审批、HIGH/CRITICAL、网络和外部写入时请求审批。 |
| `NEVER` | 永不询问；原本需要审批的操作直接拒绝。 |

`ToolDefinition.defaultRisk` 是风险下限，不是最终结论。比如同一个 `exec_process` 调用 `mvn test`
和调用删除命令的风险不同，命令分析器必须提升 `effectiveRisk` 并生成对应权限。

## 6. 审批与恢复不变量

1. 工具尚未派发时才能创建审批请求；等待审批期间 ToolExecution 保持在派发边界之前。
2. 参数哈希、Workspace Revision、权限配置指纹或 ApprovalKey 变化后，旧审批立即失效。
3. `ApprovalDecisionPort.decide` 必须原子且幂等，并校验 Task Attempt，旧租约拥有者不能恢复任务。
4. `DECLINE` 是模型可见工具失败；`CANCEL` 中止 Turn；两者不能扩展到 Turn 或 Session 范围。
5. `APPROVE` 只表示策略同意，实际操作仍必须通过 Sandbox。
6. 审批等待不能占用 Java 线程、Worker、容器或执行租约。
7. ApprovalKey、资源路径、命令参数和用户展示摘要禁止写入日志。

## 7. 安全日志

模块通过 `InfinityLogger` 输出：

```text
infinity.agent.policy.evaluated
```

日志只包含审批模式、决定类型、原因码、风险、副作用和权限数量，并通过 Thread、Turn、Task、Step、Tool Call MDC 关联。日志不会包含：

- 工具参数；
- 路径、命令、域名或外部资源；
- ApprovalKey；
- 用户可见审批摘要；
- Prompt、源码或 Secret。

## 8. 扩展方式

自定义策略可以实现 `ToolPolicyEngine`，但必须保持封闭的三态决定和 Sandbox 独立性。工具实现可同时实现
`ToolAuthorizationPlanner` 生成动态权限，不应把工具专属 JSON 解析分支堆积到统一策略引擎中。

`store-mysql` 已通过 `MySqlApprovalStore` 同时实现 `ApprovalRequestPort` 和
`ApprovalDecisionPort`。Runtime 在 ASK 时持久化请求并把 Task 收口为 `WAITING_APPROVAL`；
控制面写入决定后通过正常调度器恢复同一 Task attempt。当前只接受 `CALL` 范围，不能把
一次批准扩大为 Turn 或 Session 授权。

## 9. 测试

JUnit 用例覆盖：

- UNTRUSTED 下低风险只读自动允许；
- UNTRUSTED 下 Workspace 写请求审批；
- ON_REQUEST 下受控进程自动允许；
- NEVER 下需要审批的网络访问被拒绝；
- 只读工具请求写权限时直接拒绝。

接入父工程模块列表后运行：

```bash
./mvnw -B -ntp -pl policy-engine -am verify
```
