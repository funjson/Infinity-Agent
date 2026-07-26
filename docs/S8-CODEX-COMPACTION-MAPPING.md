# 阶段八：Codex Context Compaction 映射

## 1. 参考范围

本阶段参考固定 Codex 源码快照 `21db216db05d13713f09189fc44872d22cf47fc4` 中的：

- `codex-rs/core/src/compact.rs`
- `codex-rs/core/src/compact_remote.rs`
- Regular Task 在安全采样边界触发自动压缩的调用路径

公开源码能够证明的核心语义是：压缩有手动/自动入口、本地/远端实现、Token 阈值、
Replacement History、压缩事件和失败回退。公开资料不能证明云端摘要模型与存储实现，
因此 Infinity 不复制未知后端。

## 2. 概念映射

| Codex 参考概念 | Infinity 实现 | 说明 |
|---|---|---|
| auto compact token limit | `CompactionPolicy.triggerTokens` | 在新 Step 前判断，不在工具批次中途改变历史 |
| local compact | `LocalModelContextCompactor` | 使用当前 Provider 的普通模型请求生成结构化摘要 |
| remote compact | `CompactionMode.REMOTE`、`ContextCompactor` 端口 | 只有 Provider 具备真实原生协议时才能实现；当前明确回退 Local |
| replacement history | `CompactionRecord`、`CompactionStore.install` | 以 expected visible head 和 task attempt 条件安装 |
| compacted item/event | `agent_context_compaction` 与安全日志 | canonical Rollout 不删除，查询投影改为摘要加尾部 |
| failure fallback | `CompactionDisposition.FAILED_FALLBACK` | 失败不隐藏任何旧 Transcript |

## 3. 调用顺序

```text
RegularSessionTask Step 安全点
  → DefaultContextCompactionRuntime
  → ContextCompactionService
  → Token 估算和阈值判断
  → 选择完整旧前缀
  → ContextCompactor
  → CompactionStore 条件安装
  → StepContextSnapshot
  → 模型采样
```

选择前缀时以 Transcript 语义为边界，不能把 Assistant Tool Call 与对应 Tool Result
拆到摘要两侧。最近尾部继续保留原文，避免摘要丢失当前操作细节。

## 4. 不变量

1. 压缩只发生在没有半完成工具批次的 Step 安全点。
2. 压缩前 canonical Rollout 和 Transcript 原文永不删除。
3. 模型摘要失败、取消、超限或数据库条件安装失败时，可见历史保持原状。
4. 一个安装记录只能替换它声明的历史 head；旧 task attempt 不能覆盖新执行。
5. 模型后续输入只读取最新已安装摘要和未压缩尾部，不能同时重复注入被替换正文。
6. 日志只记录 Token 估算、范围、模式和状态，不记录历史或摘要正文。

## 5. Infinity 工程适配

- Codex 本地 Rollout 使用本地持久化语义；Infinity 使用 MySQL 条件安装和可见性投影，
  以支持多 JVM 恢复。
- OpenAI 产品后端的 `/responses/compact` 不是跨供应商通用协议。当前代码只保留
  `ContextCompactor` 端口，没有用普通 Chat Completion 伪造远端压缩。
- Token 估算是保守预算，不声称等同具体 Provider 的 tokenizer；模型窗口和保留额度来自
  创建 Task 时冻结的模型信息。

## 6. 明确边界

阶段八提供可靠压缩机制，不保证任意模型生成的摘要语义无损。目标、约束、失败尝试、
验证事实和未完成事项的保留质量必须由阶段场景评测验证，不能仅凭编译通过宣称完成。
