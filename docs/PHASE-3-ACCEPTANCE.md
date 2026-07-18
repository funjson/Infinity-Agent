# 阶段三验收标准：真实模型双协议适配

## 1. 阶段目标

阶段三把真实模型接入 Agent Runtime，同时保持 Runtime 与具体 SDK、Endpoint 和供应商参数解耦。

```text
Agent Runtime
    ↓ ModelGateway
RoutingModelGateway
    ├── Responses API
    ├── Chat Completions API
    └── Fake Model
```

## 2. 完成范围

- 新增 `model-openai` Maven 模块；
- 使用官方 OpenAI Java SDK；
- 实现 Responses API 模型网关；
- 实现 Chat Completions 兼容模型网关；
- 支持文本、Function Tool Call、Tool Result 回传和 Token Usage；
- 支持 OpenAI、DeepSeek、GLM、Kimi 与 vLLM 的外部化配置；
- SDK 自动重试关闭，错误统一交给 Runtime 分类和重试；
- Fake Model 默认保留，未配置 API Key 时控制面仍可启动。

## 3. 验收标准

| 编号 | 验收内容 | 预期结果 |
|---|---|---|
| S3-01 | Maven 模块边界 | `agent-runtime` 不依赖 `com.openai.*` |
| S3-02 | Responses 文本输出 | 转换为 `ModelTextOutput` |
| S3-03 | Responses 工具调用 | 转换为 `ModelToolCallOutput` |
| S3-04 | Responses 工具结果回传 | 使用原始 `callId` 关联 |
| S3-05 | Chat 文本输出 | 转换为 `ModelTextOutput` |
| S3-06 | Chat 工具调用 | 转换为 `ModelToolCallOutput` |
| S3-07 | 相邻 Chat 工具调用回放 | 合并为同一个助手消息 |
| S3-08 | 多供应商路由 | 按 `providerId` 选择网关 |
| S3-09 | 未注册供应商 | 返回 `UNSUPPORTED_CAPABILITY` |
| S3-10 | 429 | 转换为可重试 `RATE_LIMIT` |
| S3-11 | 5xx 和网络错误 | 转换为可重试传输异常 |
| S3-12 | 401/403 | 转换为不可重试认证异常 |
| S3-13 | SDK 重试 | 客户端 `maxRetries` 固定为零 |
| S3-14 | 凭证保护 | 配置文本、日志和异常不包含 API Key |
| S3-15 | 无真实供应商环境 | Fake Model 可继续启动和验收 |

## 4. 测试 Case

- `OpenAiProviderConfigTest`：凭证脱敏和协议校验；
- `RoutingModelGatewayTest`：供应商路由和未知供应商；
- `OpenAiJsonCodecTest`：同一工具结构转换为两类 SDK 参数；
- 原有 Runtime/Harness 25 项回归测试；
- 控制面 Spring Boot ApplicationContext 测试；
- MySQL Store 集成测试。

## 5. 明确未完成范围

阶段三当前是同步协议适配基线，不把以下能力冒充为已完成：

- SSE 流式文本与工具参数增量；
- DeepSeek `reasoning_content` 等供应商私有思考字段回放；
- Responses 托管 Web Search、File Search、Computer Use；
- 模型能力在线探测；
- 代码仓库读取和 Docker Sandbox。

这些能力分别进入后续协议增强和代码仓库 Agent 阶段。
