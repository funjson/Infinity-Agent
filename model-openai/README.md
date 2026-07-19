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
调用供应商接口
   ↓
解析文本、工具调用和 Token 用量
   ↓
ModelStep
```

SDK 自带重试被关闭，429、5xx 和网络错误统一映射为 `ModelException`，由 Agent Runtime 执行退避和重试。
协作式取消属于 Agent Task 生命周期控制流，两个协议网关和错误映射器都会原样传播取消异常，
不会把用户中断误分类成可重试的供应商传输故障。

Responses `incomplete_details.reason=max_output_tokens` 与 Chat `finish_reason=length` 会转换为
`ModelStopReason.MAX_OUTPUT`，Responses `failed` 转换为 `ModelStopReason.FAILED`，不会伪装成
可重试传输异常。网关只返回已完成文本与明确完成的 Provider State，并删除该响应的所有
Function Call；具体的 Step 与任务失败收口仍由 `agent-runtime` 统一完成。Responses 的
`incomplete_details.reason=content_filter`、缺失或未知 reason 与 Chat `content_filter` 一样，
在输出进入 Runtime 前按不可继续的协议失败处理，不能误报成输出预算耗尽。

## 4. 核心类

| 类型 | 职责 |
|---|---|
| `OpenAiProviderConfig` | 保存供应商协议、基础地址、凭证和超时，对凭证脱敏并生成不含凭证的路由指纹。 |
| `ChatWireProfile` | 显式描述 Chat 的指令角色、Token 字段、可选参数与 `reasoning_content` 回放契约。 |
| `ChatInstructionRole` | 区分兼容默认的 `system` 与经验证才能使用的 `developer` 指令角色。 |
| `ChatTokenLimitField` | 区分 `max_tokens` 和 `max_completion_tokens` 线协议字段。 |
| `OpenAiClientFactory` | 按供应商复用 SDK 客户端、连接池和线程池，并在关闭时释放资源。 |
| `OpenAiErrorMapper` | 把 SDK 与 HTTP 异常转换为 Runtime 可理解的错误分类。 |
| `OpenAiJsonCodec` | 把 Jackson 3 解析的工具 JSON Schema 转换成 SDK 参数对象。 |
| `OpenAiResponsesModelGateway` | 调用 Responses API，支持文本、工具调用和工具结果回传。 |
| `OpenAiChatCompletionsModelGateway` | 调用 Chat Completions 兼容接口，支持 DeepSeek、GLM、Kimi 等供应商的标准兼容能力。 |
| `RoutingModelGateway` | 按 `providerId` 路由到具体供应商网关，并实现控制面只读的供应商目录。 |

## 5. 支持边界

当前支持：

- 同步文本生成；
- 单个或多个 Function Tool Call；
- Tool Result 多轮回传；
- Responses 与 Chat Completions 双协议；
- Responses 顶层 `instructions` 基础指令映射；
- Chat 按显式 `ChatInstructionRole` 映射 `system` 或 `developer` 基础指令；
- 自定义 `baseUrl`；
- Runtime 统一重试；
- 请求前后协作式取消检查；
- Responses reasoning item 有序持久化与回放；
- 显式开启后的 Chat `reasoning_content` 有序回放；
- 截断与失败终态保留已完成非工具项，但在工具派发前删除全部 Function Call；
- 拒绝与 `content_filter` 在工具派发前以协议错误拦截。

本阶段不宣称已经实现：

- 流式增量事件；
- OpenAI 托管 Web Search、File Search 或 Computer Use；
- 模型能力自动探测。

这些能力将在后续协议增强阶段逐项增加，避免把供应商私有行为伪装成统一标准。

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
