# 阶段九：Codex Memory 映射

## 1. 参考范围

本阶段参考固定 Codex 源码快照 `21db216db05d13713f09189fc44872d22cf47fc4` 中
`codex-rs/memories` 的 Phase 1、Phase 2、存储、提示和读取流程。

公开实现展示的是“两阶段长期记忆流水线”，不是把聊天记录直接写入向量库：

1. Phase 1 按 Rollout 独立提取候选；
2. Phase 2 全局串行整合、去重和更新；
3. 初始上下文读取紧凑摘要；
4. 需要细节时渐进读取来源与记忆正文。

## 2. 概念映射

| Codex 参考概念 | Infinity 实现 | 说明 |
|---|---|---|
| rollout candidate | `MemoryCandidate` | 只由成功根 Task 入队 |
| Phase 1 extraction | `MemoryPipeline.extract`、`MemoryModel.extract` | 每候选独立租约、attempt 与结果 |
| bounded parallel extraction | `BoundedMemoryExecutor` | 固定许可，不使用 common ForkJoin Pool |
| Phase 2 consolidation | `MemoryPipeline.consolidate` | 全局单租约串行执行 |
| memory summary | `agent_memory_summary`、`MemoryWorldStateProvider` | 只作路由摘要，不预载全部正文 |
| memory files/details | `MemoryDocument` | MySQL 文档投影，带 revision、状态和 citations |
| progressive read | `search_memory`、`read_memory` | 先搜索再按 ID 读取 |
| source provenance | `MemorySource`、`agent_memory_citation` | 可以回到 canonical Rollout 重新验证 |

## 3. 调用顺序

```text
根 Task 成功并释放 Runtime 资源
  → MemoryTaskCompletionListener.enqueue
  → MemoryPipelineMonitor
  → claimCandidates（Phase 1 租约）
  → CanonicalRolloutMemorySourceReader
  → Secret Redaction
  → GatewayMemoryModel.extract
  → EXTRACTED / NO_OUTPUT / FAILED
  → 全局 Consolidation Lease
  → GatewayMemoryModel.consolidate
  → Summary + Documents + Citations 原子安装
```

提取和整合模型请求不开放 Agent 工具，避免记忆后台任务产生新的外部副作用。

## 4. 优先级与时效

记忆属于历史推断，优先级低于：

1. 系统和开发者安全规则；
2. 用户当前输入；
3. 当前项目规则；
4. 当前 Step 的实时工具结果。

`ACTIVE` 可搜索；`STALE` 只允许精确读取并要求重验；`RETIRED` 不再对模型暴露。记忆的
来源引用用于重新读取原始事实，不能把旧摘要当作永久真相。

## 5. Infinity 工程适配

Codex 当前实现以本地 memory 文件和汇总文件表达投影。Infinity 为多 JVM 控制面使用
MySQL Candidate/Lease/Summary/Document/Citation 表，但保留两阶段、全局串行、来源追溯和
渐进读取语义。这是明确的 **Infinity 工程适配**。

## 6. 明确边界

- 当前没有向量数据库；搜索使用可解释的数据库文本匹配。
- 当前不实现“自动相信记忆”的决策器；是否调用读取工具仍由模型根据摘要和工具说明决定。
- 当前不为 Subagent 生成候选，因为 Subagent 属于阶段十一。
- 记忆模型质量与 Secret 检测召回率需要场景评测，不能由类型结构保证。
