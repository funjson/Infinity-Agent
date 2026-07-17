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
├── exception    统一异常分类
├── message      统一消息历史
├── output       统一采样结果
├── protocol     外部协议类型
└── request      统一采样请求
```

## 4. 类说明

### 根接口

| 类 | 职责 |
|---|---|
| `ModelGateway` | Runtime 调用任意模型 Provider 的唯一入口。实现需要支持取消并返回统一 `ModelStep`。 |

### protocol 与 exception

| 类 | 职责 |
|---|---|
| `ModelProtocol` | 区分 OpenAI Responses、OpenAI Chat Completions 和原生厂商协议。 |
| `ModelErrorKind` | 把限流、超时、网络、认证、上下文超限、错误请求等异常转换为稳定分类。 |
| `ModelException` | 模型适配器向 Runtime 抛出的标准异常，携带是否可重试的信息。 |

### request

| 类 | 职责 |
|---|---|
| `ModelRequest` | 封装 Thread、Turn、Task、Step、消息、工具目录、并行开关和输出预算。 |
| `ModelToolDefinition` | 向模型公开的工具名称、中文说明和 JSON Schema。 |

### message

| 类 | 职责 |
|---|---|
| `ModelMessage` | 所有 Provider 无关消息的密封接口。 |
| `ModelRole` | 定义开发者、用户、助手和工具角色。 |
| `DeveloperModelMessage` | 系统约束、环境变化和中断标记等高优先级消息。 |
| `UserModelMessage` | 用户输入和 Steer 输入。 |
| `AssistantTextMessage` | 已持久化的助手文本。 |
| `AssistantToolCallMessage` | 已持久化的助手工具调用及原始参数。 |
| `ToolResultMessage` | 工具执行后回传给模型的观察结果。 |

### output

| 类 | 职责 |
|---|---|
| `ModelOutput` | 单次采样输出项的密封接口。 |
| `ModelTextOutput` | 普通助手文本输出。 |
| `ModelToolCallOutput` | 结构化工具调用输出。 |
| `ModelStep` | 一次完整采样，包含多个输出项、停止原因和 Token 用量。 |
| `ModelStopReason` | 区分最终回答、需要工具、长度限制等停止原因。 |
| `ModelUsage` | 统一记录输入、缓存输入、输出和推理 Token。 |

## 5. 扩展方式

新增模型厂商时：

1. 新建独立 Adapter 模块；
2. 实现 `ModelGateway`；
3. 将厂商请求和响应映射为本模块类型；
4. 保留厂商特有但后续轮次必须回放的扩展字段；
5. 不把厂商 SDK 类型泄漏到 `agent-runtime`。
