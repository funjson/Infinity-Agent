# ADR-001：模型协议采用双 Adapter，而非 Responses-only

## 状态

已接受。

## 背景

系统需要调用 OpenAI、DeepSeek、GLM、Kimi 以及本地开源模型。不同供应商所谓“OpenAI compatible”通常只覆盖 Chat Completions，并不保证支持 Responses API。

## 决策

Agent Runtime 只依赖内部 `ModelGateway`。外部协议通过独立 Adapter 实现：

```text
OpenAiResponsesModelGateway
OpenAiChatCompletionsModelGateway
```

Provider 配置必须显式声明协议，不能只根据 `baseUrl` 猜测。

```yaml
protocol: openai-responses
# 或
protocol: openai-chat-completions
```

第一版使用官方 `openai-java` SDK，但 SDK 类型不得进入 `agent-domain`、`agent-runtime`、`tool-spi`。

## 结果

- OpenAI 与支持 `/responses` 的 vLLM 可使用 Responses。
- DeepSeek、GLM、Kimi 默认使用 Chat Completions。
- 厂商特有字段必须保存在 Provider Metadata 中，以支持多轮回放。
- 服务端会话 ID 只能作为优化信息，MySQL 事件记录才是系统事实来源。
