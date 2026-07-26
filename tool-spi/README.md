# tool-spi

## 1. 模块职责

该模块定义 Agent 工具的能力说明、执行上下文、结果和异常契约。它不负责真正的并行调度、权限审批或持久化，这些由 Runtime Harness 实现。

## 2. 架构位置

```text
模型 Tool Call
      │
      ▼
ToolCallRuntime
      │
      ▼
  AgentTool
      │
      ▼
文件 / Shell / Git / MCP / 企业工具
```

## 3. 包结构

```text
dev.infinityagent.tool
├── AgentTool
├── catalog       大规模工具目录、暴露和外部来源
├── definition    工具能力元数据
├── execution     调用、上下文和结果
└── exception     标准执行异常
```

## 4. 类说明

| 类 | 职责 |
|---|---|
| `AgentTool` | 工具定义和执行方法的统一接口。 |
| `AgentToolSource` | 从 MCP、Context Source 等外部目录加载一组 AgentTool；只负责发现，不绕过 Harness。 |
| `ToolCatalogMetadata` | 保存命名空间、关键词和暴露策略，供可解释的渐进检索使用。 |
| `ToolExposure` | 区分直接公开、搜索后公开和仅内部可执行三种目录语义。 |
| `ToolDefinition` | 保存名称、中文说明、参数 Schema、副作用、风险、并行语义、幂等性和超时。 |
| `ToolSideEffect` | 描述只读、Runtime 状态写、Workspace 写、进程、网络、外部系统写和宿主修改。 |
| `ToolRisk` | 提供策略层使用的基础风险等级。 |
| `ToolParallelism` | 声明工具可与其他并行安全工具重叠，还是必须排他执行。 |
| `ToolIdempotency` | 决定未知终态能否自动重放。 |
| `ToolCall` | 模型产生的调用标识、工具名和原始参数文本。 |
| `ToolContext` | 提供 Thread、Turn、Task、Step、快照指纹、Workspace 版本、持久化 Task attempt 和取消信号；该 attempt 不是网络或工具内部重试次数。 |
| `ToolResult` | 表示成功、模型可见失败、致命失败、取消和上下文漂移。 |
| `ToolFailureKind` | 决定失败是否继续模型循环、终结任务或转人工对账。 |
| `ToolExecutionException` | 工具主动报告的标准化异常，不用于未知的进程级故障。 |

## 5. 工具实现约束

- 模型参数属于不可信输入，工具必须完整校验。
- 可修复的参数错误应返回模型可见失败，不应击穿整个 Turn。
- 工具必须持续观察 `CancellationSignal`。
- 非幂等工具必须准确声明 `NON_IDEMPOTENT`。
- 修改 Workspace 的工具必须声明副作用，Runtime 才能执行漂移检测。
- Goal/Plan 等仅修改带 CAS 的内部事实的工具声明 `RUNTIME_STATE_WRITE`；该标记不授予文件、
  进程、网络或外部系统能力。
- 工具实现不得自行绕过 Runtime 写入数据库终态。

## 6. 构建与测试

本模块当前只定义工具契约，没有可执行行为测试，因此 POM 显式关闭 `failIfNoTests`。工具元数据一致性由具体工具模块测试；一旦 SPI 增加默认行为或校验逻辑，应在本模块增加 JUnit 并删除豁免。

```bash
./mvnw -B -ntp -pl tool-spi -am verify
```
