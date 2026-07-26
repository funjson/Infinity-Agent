# 阶段十：Codex Tool、Skill、MCP 与上下文扩展映射

## 1. 参考范围

本阶段参考固定 Codex 源码快照 `21db216db05d13713f09189fc44872d22cf47fc4` 中的工具
注册表、延迟工具加载、Skills、MCP 工具和 Web Search 事件语义。MCP Java 接入使用官方
SDK `io.modelcontextprotocol.sdk` 2.0.0。

## 2. 大规模工具目录

| Codex 思路 | Infinity 实现 |
|---|---|
| 模型可见工具规格与真实执行处理器分离 | `ToolCatalogSnapshot` 同时持有执行器和模型定义 |
| 直接、延迟和隐藏暴露 | `ToolExposure.DIRECT/DEFERRED/HIDDEN` |
| 工具搜索只返回相关定义 | `ToolCatalogState`、`ToolSearchTool` |
| 工具最终仍走统一 Runtime | `ToolCallRuntime`、Policy、Approval、Ledger、Gate |

`tool_search` 只读取 `ToolCatalogMetadata` 的名称、说明、命名空间和关键词，结果具有固定
上限和确定排序。命中工具从下一 Step 起公开。激活记录保存首次来源 Step；恢复未完成
搜索 Step 时排除自身激活，保持该 Step 原采样目录不变。

## 3. Skills

```text
配置 Skill Roots
  → SkillDiscovery
  → World State 只注入 name/description/source
  → read_skill(name)
  → 安全读取完整 SKILL.md
```

Skill 是模型工作流知识，不是 Tool，也不是权限。读取正文不能新增网络、文件、命令或审批
能力。Infinity 不向模型暴露宿主绝对路径，只公开稳定 source 标识。

## 4. MCP

```text
Streamable HTTP Client.initialize
  → tools/list 分页
  → McpToolSource
  → mcp__server__tool（DEFERRED）
  → tool_search
  → ToolCallRuntime
  → tools/call
```

MCP Tool Annotations 只是远端提示，不作为授权事实。没有管理员策略时，远端工具默认按
外部系统写入、高风险、排他、非幂等处理。远端正文和参数不能写入结构化日志。

当前只实现 Tool Client。MCP Sampling、Roots、Elicitation 和 MCP Server 不在阶段十范围内，
不能从 Tool Client 推断这些能力已经完成。

## 5. Web、RAG 与知识源

`context-source-spi` 把它们建模为带 citation、预算和时效的 DEFERRED Agent Tool：

```text
ContextSource
  → ContextSourceTool
  → tool_search
  → 统一 Harness
  → ContextSourceResult（不可信正文 + citations）
```

本阶段没有伪造 Web Search、向量库或 Deep Research Provider。只有应用实际提供
`ContextSource` Bean 时才注册工具。Deep Research 是更上层的多步骤研究编排，不能仅凭一个
查询 SPI 宣称完成。

## 6. 不变量

1. 模型不可见 HIDDEN 工具。
2. DEFERRED 工具未激活前不占用模型工具 Schema 上下文。
3. 搜索和激活不改变工具的 Policy、Risk、幂等性或 Sandbox。
4. Skill、MCP、Web 和 RAG 内容一律是不可信数据。
5. 所有外部工具继续经过参数校验、审批、并行栅栏、账本、超时、取消和结果排序。
6. 无真实 Provider 时不注册硬编码返回或空实现。

## 7. Infinity 工程适配

Thread 工具激活和首次来源 Step 使用 MySQL 投影，以支持多 JVM 恢复；Codex 不一定使用
相同表结构。MCP 使用 Java SDK 与 Spring 配置装配，也是技术栈适配，不描述成 Codex 原生类。
