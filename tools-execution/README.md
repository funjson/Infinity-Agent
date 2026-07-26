# tools-execution

## 1. 模块职责

本模块实现模型可调用的 `apply_patch` 与 `exec_process`。工具只负责参数解析、工作区只读验证、
构造稳定执行请求和映射结果；任何写文件或启动模型命令的行为都必须通过 `ExecutionGateway`
进入独立 Worker。

本模块还实现 `TurnDiffTracker`，用于聚合当前 Task/Turn 中 Worker 已经确认提交的精确补丁。
它不重新读取工作区，也不会把工作区相对 `HEAD` 的全部变化误认为当前 Turn 的变化。

## 2. Codex 概念映射

- `ApplyPatchTool` 对应 Codex apply_patch handler：先解析、确定路径和精确变化，再交给 Runtime。
- `ExecProcessTool` 对应 Unified Exec 的首次进程启动语义。
- `CodexPatchParser` 支持 `*** Begin Patch`、Add、Update、Move、Delete 结构。
- `TurnDiffTracker` 对应 Codex 同名组件：保留本轮首次内容和最新内容，生成净 Unified Diff；
  收到非精确 Delta 后永久失效并清除旧结果。
- Policy、Approval、Sandbox 是调用这些工具前后的独立层，不由提示词代替。

跨 JVM `ExecutionGateway`、逻辑 Workspace ID 和 Docker Worker 是 **Infinity 工程适配**。

## 3. 核心流程

### apply_patch

```text
模型 Patch
  → 解析全部段
  → 校验所有相对路径和符号链接
  → 读取旧文件并计算新内容
  → 绑定旧内容 SHA-256
  → Policy / Approval（由 Runtime 负责）
  → ExecutionGateway
  → Worker 二次校验哈希并写入
  → 精确 AppliedPatchDelta
  → TurnDiffTracker 聚合本轮净变化
```

### exec_process

```text
program + arguments[]
  → 校验相对工作目录
  → Policy / Approval（由 Runtime 负责）
  → ExecutionGateway
  → Docker 内直接 argv 执行
  → TurnDiffTracker 失效
  → 有界 stdout/stderr 与退出码
```

`exec_process` 可能通过脚本、编译器或测试修改任意工作区文件，而当前进程协议没有返回逐文件
`AppliedPatchDelta`。因此只要跨过 Worker 派发边界，本轮精确差异就会保守失效。这是为保持
Codex“只展示能够由精确 Delta 证明的 Turn Diff”不变量所做的 **Infinity 工程适配**。

### Turn Diff 查询

```text
同一个共享 TurnDiffTracker
  ├── ApplyPatchTool.track(exact AppliedPatchDelta)
  ├── ExecProcessTool.invalidate(untracked write)
  └── 最终结果/API query(taskId, turnId)
```

查询结果分为：

- `EMPTY`：本轮没有净文件变化；
- `EXACT`：可以展示 `unifiedDiff`；
- `INVALIDATED`：出现未追踪写入，旧差异已清除，调用方必须明确展示“无法精确追踪”。

组合根必须把同一个 `TurnDiffTracker` 实例注入两个工具和查询入口。兼容用四参数工具构造器会
创建私有 Tracker，只允许旧单元测试继续编译，不能用于生产装配。

## 4. 核心类型

- `ApplyPatchTool`：补丁工具入口，只接受 Worker 确认的精确变化。
- `ExecProcessTool`：结构化进程入口，不提供 Shell 字符串接口。
- `CodexPatchParser`：在只读阶段计算确定变化。
- `ParsedPatch`：保存完整解析后的文件变化集合，并拒绝空补丁。
- `PatchPathGuard`：拒绝绝对路径、父目录跳转、敏感路径和符号链接。
- `ExecutionToolArguments`：使用 Jackson 3 严格读取结构化进程参数，不把原始 JSON 写入日志。
- `AuthorizationHashing`：为参数、命令和权限配置生成稳定摘要，不持久化敏感正文。
- `ExecutionIdentityFactory`：从持久化 Task attempt、Step 和 Tool Call 生成稳定 executionId；同一
  Task attempt 恢复时保持不变，新 attempt 必须生成新身份，不能把它与网络派发重试混为一谈。
- `SandboxProfileResolver`：由可信配置选择不可被模型提升的 Sandbox Profile。
- `TurnDiffTracker`：按 Task/Turn 聚合精确 Delta、处理移动链和失效状态，并提供最终差异查询。
- `TurnDiffSnapshot`：不可变查询结果，明确区分空、精确和失效状态。
- `TurnDiffState`：表示尚无净变化、存在精确差异或已经失效。
- `TurnDiffInvalidationReason`：记录非精确补丁、补丁结果不确定或未追踪进程写入。
- 两个工具同时实现 `ToolAuthorizationPlanner`：执行前生成命令级或路径级权限、审批键、参数哈希和
  Sandbox Profile 指纹；Runtime 不需要解析供应商工具参数来猜测风险。

## 5. 不变量

- 工具类不得使用 `ProcessBuilder` 或 Java 文件写 API。
- 所有 Patch 路径必须在审批前解析完成；任一路径失败则整个请求不派发。
- Worker 写入前必须重新校验旧内容哈希。
- `UNKNOWN` 不能转换为模型可重试失败，必须进入 Runtime 对账流程。
- Tracker 失效是单向状态转换；后续精确补丁不能证明失效期间没有遗漏写入。
- 失效时必须清除差异和缓存的源码正文，不能继续展示陈旧结果。
- 结构化日志只记录 executionId、数量和状态，不记录命令正文、Patch、源码或输出。
- `exec_process` 的静态幂等性是保守的 `NON_IDEMPOTENT`；动态 Policy 可根据实际命令进一步收紧。

## 6. 限制

当前 `exec_process` 只表示首次进程启动，不包含 Codex Unified Exec 的后台进程轮询和 stdin 续写。
后续扩展应沿用同一 executionId 和 Worker 控制协议，不能退回 Control Plane 本地进程。

当前 Turn Diff 使用完整文件内容生成 content-exact 的粗粒度 Hunk，不追求最短行级差异。这对应
Codex 差异算法超时后的安全回退形态，避免大文件差异计算占满 CPU。Tracker 目前只保存在进程内存，
最终结果持久化或发送后，生命周期拥有者必须调用 `evict` 释放源码正文。当前没有足够的 Turn 起点
快照来证明 `git diff HEAD` 只包含本轮修改，因此没有实现不准确的 Git 重建临时方案。

## 7. 结构化日志

- `infinity.agent.turn_diff.updated`：成功吸收精确 Delta；只记录变化数量和关联标识。
- `infinity.agent.turn_diff.invalidated`：精确差异失效；只记录枚举原因和关联标识。

上述事件不记录 Patch、源码正文或 Unified Diff。

## 8. 测试重点

- Patch Add、Update、Move、Delete 与上下文不匹配。
- 路径越界、敏感路径、符号链接和解析后工作区漂移。
- 同一 executionId 幂等派发。
- 取消、超时、UNKNOWN 与晚到结果。
- 确认工具源码不存在本地 ProcessBuilder 和文件写入。
- 连续 Update、Add 后 Delete、Move 链和 Task/Turn 隔离。
- 非精确 Delta 与进程派发后永久失效，且失效结果不包含旧差异。
