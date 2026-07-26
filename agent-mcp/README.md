# agent-mcp

## 1. 模块职责

本模块使用官方 MCP Java SDK 连接 MCP Server，把远端 `tools/list` 结果适配为 Infinity
`AgentTool`，并继续走统一 Tool Harness。MCP 不是绕开 Policy、Approval、超时、取消、
账本或日志约束的旁路。

## 2. 核心流程

```text
McpSyncClient.initialize
  → tools/list（含分页）
  → McpToolSource
  → mcp__{server}__{tool}（DEFERRED）
  → tool_search 激活
  → ToolCallRuntime / Policy / Approval
  → tools/call
  → ToolResult
```

## 3. 核心类型

- `McpServerConnection`：稳定服务器标识与已初始化客户端。
- `McpToolSource`：分页发现远端工具并管理客户端生命周期。
- `McpAgentTool`：远端 Tool 与内部 ToolDefinition/ToolResult 的适配器。
- `McpJsonCodec`：隔离 MCP Map/Content 与 Jackson 实现。
- `McpToolPolicy`：管理员为具体远端工具声明的副作用、风险、并行和幂等契约。
- `McpToolPolicyResolver`：管理员配置的风险契约解析；默认保守。

## 4. 安全边界

MCP `ToolAnnotations` 按协议只是提示，不能作为授权依据。没有管理员显式策略时，远端
工具一律按外部系统写入、高风险、排他、非幂等处理，并延迟暴露。远端参数、输出和异常
正文不得进入结构化日志。

## 5. Codex 映射

Codex 将 MCP 工具加入统一工具注册表，并根据工具暴露策略决定直接公开或经工具搜索
加载；执行仍进入 MCP handler 和统一事件流。Infinity 使用 Java SDK 与 MySQL 激活投影，
这是跨进程 **Infinity 工程适配**。

## 6. 验证

```text
./mvnw -pl agent-mcp -am test
```
