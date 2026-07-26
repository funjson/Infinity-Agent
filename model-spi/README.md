# model-spi

## 1. 模块职责

该模块定义模型供应商无关的输入、输出、异常和协议抽象。Agent Runtime 只能依赖这些类型，不能直接依赖 OpenAI、DeepSeek、GLM、Kimi 或其他厂商 SDK。

## 2. 架构位置

```text
                  ModelGateway
                 /            \
Responses Adapter              Chat Completions Adapter
      │                                  │
  OpenAI / vLLM             DeepSeek / GLM / Kimi / 兼容服务
```

## 3. 包结构

```text
dev.infinityagent.model
├── ModelGateway
├── ModelProviderCatalog
├── exception    统一异常分类
├── message      统一消息历史
├── output       统一采样结果
├── protocol     外部协议类型
├── request      统一采样请求
└── stream       供应商无关的拉取式采样事件
```

## 4. 类说明

### 根接口

| 类 | 职责 |
|---|---|
| `ModelGateway` | Runtime 调用任意模型 Provider 的唯一入口。`openStream` 提供拉取式事件流；仅实现同步 `generate` 的 Gateway 会由默认方法合成相同的权威完成项与终态。 |
| `ModelProviderCatalog` | 为管理界面或诊断提供供应商发现；不能授权 Thread，也不能替代精确 `ModelInfoCatalog`。 |

### protocol 与 exception

| 类 | 职责 |
|---|---|
| `ModelProtocol` | 区分 OpenAI Responses、OpenAI Chat Completions 和原生厂商协议。 |
| `ModelErrorKind` | 把临时限流、明确硬使用额度、网络、认证、上下文超限和错误请求等异常转换为稳定分类；普通 429 与 `USAGE_LIMIT_EXCEEDED` 严格分离。 |
| `ModelException` | 模型适配器向 Runtime 抛出的标准异常，携带是否可重试的信息。 |

### request

| 类 | 职责 |
|---|---|
| `ModelRequest` | 封装 Thread、Turn、Task、Step、Task fencing attempt、模型重试 attempt、冻结的 `ModelInfo`、可信基础指令、消息、工具目录和输出预算。两个 attempt 含义严格分离；安全摘要只显示消息和工具数量。 |
| `ModelToolDefinition` | 向模型公开的工具名称、中文说明和 JSON Schema。 |

### message

| 类 | 职责 |
|---|---|
| `ModelMessage` | 所有 Provider 无关消息的密封接口。 |
| `ModelRole` | 定义开发者、用户、助手和工具角色。 |
| `DeveloperModelMessage` | 只承载来自可信控制面的开发者级约束。仓库内容和 Runtime 上下文不得提升为该角色。 |
| `UserModelMessage` | 用户输入、Steer，以及由 Transcript 明确标识的 contextual user fragment。 |
| `AssistantTextMessage` | 已持久化的助手文本。 |
| `AssistantToolCallMessage` | 已持久化的助手工具调用及原始参数。 |
| `ToolResultMessage` | 工具执行后回传给模型的观察结果。 |
| `ProviderStateMessage` | 按 Transcript 顺序重建的供应商不透明状态，带归属、线协议、类型和可回放性。 |

### output

| 类 | 职责 |
|---|---|
| `ModelOutput` | 单次采样输出项的密封接口。 |
| `ModelTextOutput` | 普通助手文本输出。 |
| `ModelToolCallOutput` | 结构化工具调用输出。 |
| `ModelProviderStateOutput` | 供应商返回且后续 Turn 需要保真的有序不透明状态。 |
| `ModelStep` | Runtime 在收到明确采样终态后得到的归一化结果，包含有序输出项、停止原因和 Token 用量。 |
| `ModelStopReason` | 区分最终回答、需要工具、长度限制等停止原因。 |
| `ModelUsage` | 统一记录输入、缓存输入、输出和推理 Token。 |

### stream

模型流分成“瞬时观察事件”“权威完成项”和“采样终态”三层：

| 类 | 职责 |
|---|---|
| `ModelResponseEvent` | 所有拉取式采样事件的密封父接口。 |
| `ModelStreamEvent` | 只用于实时观察的瞬时增量父接口，不是可恢复事实。 |
| `ModelTextDelta` | 文本增量，使用 `outputIndex + contentIndex` 标识所属输出位置。 |
| `ModelToolArgumentsDelta` | 工具参数增量，使用统一 `outputIndex` 隔离并行工具调用；Responses 对应 `response.output_index`，Chat 对应 `tool_call.index`。 |
| `ModelOutputItemCompleted` | 一个供应商输出项已经完整形成的权威事件，保留事件序号、输出位置、供应商 Item ID 和归一化输出。 |
| `ModelResponseCompleted` | 一次采样正常结束的明确终态，停止原因只能是 `FINAL` 或 `TOOL_CALLS`。它不等同于整个 Turn 已经完成。 |
| `ModelResponseTerminated` | 一次采样以 `MAX_OUTPUT` 或 `FAILED` 非正常结束的统一终态，并携带最终状态确认可保留的非工具输出。 |
| `ModelResponseStream` | 通过 `next` 拉取事件，并通过 `close` 释放底层 HTTP/SSE 资源；返回空值只表示物理 EOF，不表示采样成功。 |
| `ModelStreamObserver` | 接收瞬时增量用于 UI 或诊断；观察器失败不能影响模型重试、持久化或任务终态。 |
| `ModelStreamContext` | 为增量事件关联 Thread、Turn、Task、Step 和模型重试 attempt，不携带 Prompt 或响应正文摘要。 |

事件顺序契约：

```text
零到多个 delta / ModelOutputItemCompleted（终态前可以交错）
        ↓
ModelResponseCompleted 或 ModelResponseTerminated（必须且只能一个）
```

`ModelInvocationRuntime` 只有收到明确终态才会形成最终 `ModelStep`。终态前物理 EOF、重复终态、
完成项顺序冲突或正常停止原因与工具调用不一致都属于协议错误；半截 Tool Arguments 永远不能成为
可执行工具调用。正常终态使用已经到达的完成项；非正常终态则以
`ModelResponseTerminated.retainedOutputs` 明确授权的安全非工具输出替代此前临时聚合结果。同步
Gateway 通过 `ModelResponseStream.fromStep` 产生同一套完成项和终态，因而 Runtime 不需要维护
两条采样状态机。

### 4.1 停止原因契约

| 停止原因 | Runtime 语义 |
|---|---|
| `FINAL` | 模型响应已完整结束，可进入最终回答收口。 |
| `TOOL_CALLS` | 模型输出包含完整工具调用，Runtime 可在持久化调用事实后交给 Tool Harness。 |
| `MAX_OUTPUT` | 响应因输出上限截断。已完成文本和 Provider State 可保留，但该响应的工具调用不得执行，也不得默认自动重试。 |
| `FAILED` | 供应商明确报告当前响应失败。已完成非工具项可保留，该次工具调用不得执行，并由 Harness 以稳定错误码收口。 |

`MAX_OUTPUT/FAILED` 表示供应商已返回的响应终态，不等同于连接超时、429 或可重试
5xx。是否重试传输异常由 `ModelInvocationRuntime` 的错误分类决定；已形成这两个
`ModelStopReason` 的响应不进入默认重试。

## 5. 扩展方式

新增模型厂商时：

1. 新建独立 Adapter 模块；
2. 实现 `ModelGateway`；
3. 将厂商请求、瞬时增量、权威完成项和终态映射为本模块类型；
4. 明确供应商是否存在等价的完成项事件；没有时只能在协议能够证明完整响应后合成；
5. 保留厂商特有但后续轮次必须回放的扩展字段；
6. 不把厂商 SDK 类型泄漏到 `agent-runtime`。

## 6. 构建与测试

本模块以 JUnit 验证模型协议对象的安全摘要。具体线协议映射由 `model-openai` 测试，Runtime 消费语义由
`agent-runtime` 测试；新增默认方法、校验或状态转换后，必须继续在本模块补充真实 Surefire 测试。

```bash
./mvnw -B -ntp -pl model-spi -am verify
```

## 7. ModelInfo 与供应商状态

本阶段把“供应商连接”“具体模型能力”“Runtime 本地工具执行策略”拆成三个独立概念：

```text
供应商连接（baseUrl、凭证、超时）
        ↓ 路由
ModelInfo（具体 modelId、线协议、模型能力、可信基础指令）
        ↓ 转换为无凭证 TaskModelSnapshot 并在 Turn 开始时冻结
ModelRequest

Runtime 本地工具并发栅栏
        └── 只决定本机工具如何执行，不决定线上 parallel_tool_calls 参数
```

| 类型 | 职责 |
|---|---|
| `ModelCapabilities` | 描述具体模型是否支持函数工具、协议级并行工具、严格 Schema 和推理状态回放。 |
| `ModelInfo` | 绑定 `ModelRef`、模型协议、`ModelCapabilities` 和可信基础指令，并携带不含凭证的协议配置与 Provider 路由指纹。其安全摘要不展开指令正文。 |
| `ModelInfoCatalog` | 在 Turn 创建和恢复时按精确 `ModelRef` 解析模型信息；未知模型直接拒绝。 |
| `StaticModelInfoCatalog` | 测试或静态装配使用的不可变模型目录，`list()` 按 `providerId/modelId` 稳定排序，不使用供应商级能力猜测。 |
| `ProviderStateMessage` | 表示 Transcript 重建后需要交给协议适配器回放的不透明供应商状态。 |
| `ModelProviderStateOutput` | 表示单次模型响应中按原始顺序产生、需要持久化的供应商状态。 |

`ModelInfo.toTaskModelSnapshot()` 输出包含可信基础指令但不含 Provider 凭证的执行契约；恢复时先比较当前目录快照，完全一致后
才由 `ModelInfo.fromTaskModelSnapshot()` 重建请求对象。Provider API Key 轮换不参与比较，协议、
基础指令、四个能力位、Chat/Responses Profile 或 Route 指纹变化则必须阻断旧 Task。

`ModelRequest` 把基础指令与普通消息显式分层，并校验正文必须与冻结的 `ModelInfo` 完全一致。
`ModelRequestSecurityTest` 验证 `ModelInfo` 与 `ModelRequest` 的 `toString()` 不包含基础指令、消息正文
或工具说明，避免 record 默认摘要绕过结构化日志约束。

`ModelInfoCatalog.list()` 只返回 Runtime 内部完整模型信息，不能直接作为客户端协议。App Server
必须重新投影为脱敏目录，排除基础指令、端点、API Key、协议指纹和路由指纹。为保持现有 Runtime
测试及最小嵌入实现的函数式解析入口，接口默认返回空目录；生产 `RoutingModelGateway` 与
`StaticModelInfoCatalog` 必须覆盖目录枚举。

供应商状态的核心流程：

```text
Responses reasoning item / Chat reasoning_content
        ↓ Adapter 保留原始 JSON 与归属
ModelProviderStateOutput
        ↓ Runtime 按响应顺序持久化
Transcript PROVIDER_STATE
        ↓ 重启后恢复
ProviderStateMessage
        ↓ 仅同 providerId + protocol + stateType 可回放
下一次模型请求
```

该流程对应 Codex 保留 Responses reasoning item 的语义；Chat Completions 与多供应商支持是
Infinity 工程适配。任何不可回放状态、跨供应商状态或能力不匹配都必须在发送请求前阻断。

控制面准入必须调用 `ModelInfoCatalog.require(ModelRef)`；`ModelProviderCatalog.supports(providerId)`
只表示供应商可发现，不代表任意模型 ID、能力或线协议已经登记。
