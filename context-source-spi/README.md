# context-source-spi

## 1. 模块职责

本模块把 Web Search、企业 RAG、知识库查询和研究型检索统一视为“上下文来源工具”，
而不是 Runtime 内置记忆或可信指令。它只定义协议和 Tool Adapter，不虚构任何搜索、
爬取、向量索引或 Deep Research 实现。

## 2. 核心流程

```text
具体 ContextSource
  → ContextSourceTool（DEFERRED）
  → tool_search 激活
  → Policy / Approval / Tool Harness
  → ContextSource.query
  → 带 citation 的不可信上下文结果
```

## 3. 核心类型

- `ContextSourceDefinition`：名称、说明、参数 Schema、网络与关键词元数据。
- `ContextSource`：供应商实现的查询端口。
- `ContextSourceResult`：正文、引用、截断和时效信息。
- `ContextCitation`：保存来源标题、URI 和可选定位信息，不把引用正文提升为指令。
- `ContextSourceResultCodec`：隔离查询参数/结果 JSON 与 Provider 无关 SPI。
- `ContextSourceTool`：把来源适配为统一 AgentTool，并保持延迟暴露。

## 4. Codex 映射和边界

Codex 的 Web Search 可能是模型供应商原生能力，也可能以工具事件参与上下文。Infinity
只复用“能力开关、工具事件、不可信结果、引用和预算”语义。具体 Web/RAG Provider 必须
由单独模块实现；没有配置 Provider 时不注册假工具。

## 5. 验证

```text
./mvnw -pl context-source-spi -am test
```
