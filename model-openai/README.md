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
转换消息历史和工具 JSON Schema
   ↓
调用供应商接口
   ↓
解析文本、工具调用和 Token 用量
   ↓
ModelStep
```

SDK 自带重试被关闭，429、5xx 和网络错误统一映射为 `ModelException`，由 Agent Runtime 执行退避和重试。

## 4. 核心类

| 类型 | 职责 |
|---|---|
| `OpenAiProviderConfig` | 保存供应商协议、基础地址、凭证、超时和工具结构策略，并对凭证脱敏。 |
| `OpenAiClientFactory` | 按供应商复用 SDK 客户端、连接池和线程池，并在关闭时释放资源。 |
| `OpenAiErrorMapper` | 把 SDK 与 HTTP 异常转换为 Runtime 可理解的错误分类。 |
| `OpenAiJsonCodec` | 把 Jackson 3 解析的工具 JSON Schema 转换成 SDK 参数对象。 |
| `OpenAiResponsesModelGateway` | 调用 Responses API，支持文本、工具调用和工具结果回传。 |
| `OpenAiChatCompletionsModelGateway` | 调用 Chat Completions 兼容接口，支持 DeepSeek、GLM、Kimi 等供应商的标准兼容能力。 |
| `RoutingModelGateway` | 按 `providerId` 路由到具体供应商网关。 |

## 5. 支持边界

阶段三当前支持：

- 同步文本生成；
- 单个或多个 Function Tool Call；
- Tool Result 多轮回传；
- Responses 与 Chat Completions 双协议；
- 自定义 `baseUrl`；
- Runtime 统一重试；
- 请求前后协作式取消检查。

本阶段不宣称已经实现：

- 流式增量事件；
- DeepSeek `reasoning_content` 等供应商私有思考字段回放；
- OpenAI 托管 Web Search、File Search 或 Computer Use；
- 模型能力自动探测。

这些能力将在后续协议增强阶段逐项增加，避免把供应商私有行为伪装成统一标准。

## 6. 安全约束

- API Key 只进入 SDK 客户端，不进入日志、异常消息或 Transcript；
- `OpenAiProviderConfig#toString()` 永远对凭证脱敏；
- 日志只能记录供应商标识、状态码和错误类型；
- 工具参数仍由 Agent Runtime 的 Tool Harness 校验和执行，模型网关不直接调用工具。
