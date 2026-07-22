# model-openai

## 1. 模块职责

该模块使用官方 OpenAI Java SDK，把 Infinity Agent 的 `ModelRequest` 转换为两类外部协议：

- OpenAI Responses API；
- OpenAI Chat Completions 兼容协议。

Runtime 只依赖 `model-spi`，不会直接出现 SDK 类型。

## 2. 架构位置

```text
Agent Runtime
    ↓ ModelGateway
RoutingModelGateway
    ├── OpenAiResponsesModelGateway
    └── OpenAiChatCompletionsModelGateway
            ↓
      OpenAI Java SDK
```

## 3. 核心流程

```text
ModelRequest
   ↓
校验 providerId 与协议
   ↓
映射冻结的可信基础指令
   ↓
转换消息历史和工具 JSON Schema
   ↓
streaming=false？
   ├── 是：同步调用并由 ModelGateway 默认桥接成完成项与终态
   └── 否：调用供应商流式接口
              ├── delta → 只读观察事件
              ├── 权威完成项 → ModelOutputItemCompleted
              └── 明确终态 → ModelResponseCompleted/Terminated
                                ↓
                         ModelInvocationRuntime
                                ↓
                         归一化 ModelStep
```

SDK 自带重试被关闭，429、5xx 和网络错误统一映射为 `ModelException`，由 Agent Runtime 执行退避和重试。
协作式取消属于 Agent Task 生命周期控制流。流式网关使用 SDK `AsyncStreamResponse`，
`AsyncSdkEventCursor` 在连接建立与读取期间始终持有可关闭句柄，再通过有界队列把异步回调
局部转换为 Runtime pull 语义。取消会关闭底层流并唤醒阻塞读取；该异步边界不会扩散到
Harness，也不会把用户中断误分类成可重试的供应商传输故障。

Responses 与 Chat 的流式语义不能混为一套线协议：

- Responses 的文本和 Function Arguments delta 只用于观察；`output_item.done` 立即转换为
  权威 `ModelOutputItemCompleted`；只有 `response.completed/failed/incomplete` 形成采样终态，
  物理 EOF 本身不表示成功；
- Chat Completions 没有与 `output_item.done` 等价的事件。适配器持续消费流，要求收到
  `finish_reason` 并正常到达物理 EOF，再用 SDK accumulator 合成完成项；这是明确的
  **Infinity 多供应商工程适配**；
- Chat 工具参数按 `tool_call.index` 独立拼接，Responses 按 `output_index` 归属，不能依靠
  delta 到达顺序猜测并行调用；
- Chat 兼容供应商的 `reasoning_content` 不由标准 SDK accumulator 保证拼接，因此适配器在
  Profile 明确允许时独立累计，并在最终完整响应中按 Provider State 规则回放。

Responses `incomplete_details.reason=max_output_tokens` 与 Chat `finish_reason=length` 会转换为
`ModelStopReason.MAX_OUTPUT`，Responses `failed` 转换为 `ModelStopReason.FAILED`，不会伪装成
可重试传输异常。网关只返回已完成文本与明确完成的 Provider State，并删除该响应的所有
Function Call；具体的 Step 与任务失败收口仍由 `agent-runtime` 统一完成。Responses 的
`incomplete_details.reason=content_filter`、缺失或未知 reason 与 Chat `content_filter` 一样，
在输出进入 Runtime 前按不可继续的协议失败处理，不能误报成输出预算耗尽。

## 4. 核心类

| 类型 | 职责 |
|---|---|
| `OpenAiProviderConfig` | 保存供应商协议、基础地址、凭证、超时和流式开关，对凭证脱敏并生成不含凭证的路由指纹。流式模式变化会改变指纹。 |
| `ChatWireProfile` | 显式描述 Chat 的指令角色、Token 字段、可选参数、`reasoning_content` 回放与流式 Usage 参数契约。 |
| `ChatInstructionRole` | 区分兼容默认的 `system` 与经验证才能使用的 `developer` 指令角色。 |
| `ChatTokenLimitField` | 区分 `max_tokens` 和 `max_completion_tokens` 线协议字段。 |
| `OpenAiClientFactory` | 按供应商复用 SDK 客户端、连接池和线程池，并在关闭时释放资源。 |
| `OpenAiErrorMapper` | 把 SDK 与 HTTP 异常转换为 Runtime 可理解的错误分类。 |
| `OpenAiJsonCodec` | 把 Jackson 3 解析的工具 JSON Schema 转换成 SDK 参数对象。 |
| `AsyncSdkEventCursor` | 用有界队列把 SDK 异步回调转换为可取消 pull 游标，并在消费者变慢时提供背压。 |
| `OpenAiResponsesModelGateway` | 调用 Responses API；根据配置选择同步或流式端点，并把完整 Output Item 映射为供应商无关输出。 |
| `OpenAiChatCompletionsModelGateway` | 调用 Chat Completions 兼容接口；根据配置选择同步或流式端点，支持 DeepSeek、GLM、Kimi 等供应商的显式兼容能力。 |
| `ResponsesStreamAssembler` | 拉取 Responses SSE，发布瞬时 delta、`output_item.done` 权威完成项和明确采样终态，并用 SDK accumulator 校验最终组装结果。 |
| `ChatCompletionStreamAssembler` | 拉取 Chat chunk，隔离文本、工具参数和 `reasoning_content` 增量；在 `finish_reason + EOF` 后合成权威完成项。 |
| `RoutingModelGateway` | 按 `providerId` 路由同步调用和 `openStream`，并实现控制面只读的供应商目录。 |

## 5. 支持边界

当前支持：

- 同步文本生成，以及通过统一事件契约桥接的同步采样；
- Responses 与 Chat Completions 的真实流式文本增量；
- Responses Function Arguments 与 Chat Tool Call Arguments 增量；
- 多个并行工具调用的增量隔离；
- Responses `output_item.done` 权威完成项与明确采样终态；
- Chat `finish_reason + EOF` 完整性校验和完成项合成；
- 单个或多个 Function Tool Call；
- Tool Result 多轮回传；
- Responses 与 Chat Completions 双协议；
- Responses 顶层 `instructions` 基础指令映射；
- Chat 按显式 `ChatInstructionRole` 映射 `system` 或 `developer` 基础指令；
- 自定义 `baseUrl`；
- Runtime 统一重试；
- 连接建立和读取阶段的协作式取消，以及阻塞 pull 的主动唤醒；
- 经 `ChatWireProfile` 显式允许时请求 `stream_options.include_usage`；不兼容端点安全降级为未知 Usage；
- Responses reasoning item 有序持久化与回放；
- 显式开启后的 Chat `reasoning_content` 有序回放；
- 截断与失败终态保留已完成非工具项，但在工具派发前删除全部 Function Call；
- 拒绝与 `content_filter` 在工具派发前以协议错误拦截。

当前仍不宣称已经实现：

- WebSocket Responses 传输降级；
- 把模型 delta 直接作为可恢复 Transcript 事实；
- 控制面对客户端的模型增量 SSE 转发；
- OpenAI 托管 Web Search、File Search 或 Computer Use；
- 模型能力自动探测。

模型增量只进入 `ModelStreamObserver`。工具调用必须等到协议能够证明对应输出完整，且仍然经过
Runtime 的持久化批次、Tool Harness、Policy 与执行边界，不能从半截参数或 UI 事件直接派发。

## 6. 安全约束

- API Key 只进入 SDK 客户端，不进入日志、异常消息或 Transcript；
- 可信基础指令只进入线协议请求，不进入日志、异常消息、配置 `toString()` 或普通 Transcript；
- `OpenAiProviderConfig#toString()` 永远对凭证脱敏；
- 日志只能记录供应商标识、状态码和错误类型；
- 工具参数仍由 Agent Runtime 的 Tool Harness 校验和执行，模型网关不直接调用工具。
- Turn 指纹包含规范化 `baseUrl`、协议和超时生成的脱敏路由指纹；API Key 永远不参与指纹。

## 7. 真实协议测试

`OpenAiGatewayWireTest` 启动本机回环 HTTP 服务，仍通过官方 OpenAI Java SDK 完成 Responses 和 Chat 的两步工具循环。测试不读取任何 API Key，并校验 Responses 顶层 `instructions`、Chat `system/developer` 指令角色、推理状态、复合 assistant 消息与工具结果的线协议回放。
测试同时校验 Responses `max_output_tokens/failed/content_filter` 和 Chat
`length/content_filter`：输出预算耗尽或明确失败时保留已完成 Provider State，响应内
Function Call 不进入 Runtime；内容过滤不会向 Runtime 暴露响应正文。

S4.2 的流式协议测试还应固定以下契约：Responses `output_index` 与 Chat `tool_call.index`
不会串线；terminal 前 EOF 失败关闭；Chat 缺少 `finish_reason` 不能合成完成项；取消能关闭
阻塞流；usage-only chunk 不会被误判为业务增量；多段 `reasoning_content` 按原始顺序拼接。
测试是否实际执行必须由 Maven/Surefire 的真实结果报告，不从 README 或源码存在性推导。
