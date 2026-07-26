# agent-memory

## 1. 模块职责

本模块实现 Codex `codex-rs/memories` 的两阶段长期记忆语义，不把聊天历史或一次模型
输出直接当作可信知识库。

## 2. 核心流程

```text
成功完成的根 Task
      ↓ enqueue
Phase 1：按 Rollout 独立提取
      ↓ MemoryExtraction
Phase 2：全局单租约整合、去重和淘汰
      ↓
Memory Summary + MemoryDocument
      ↓
摘要注入 / search_memory / read_memory
```

Phase 1 可以并行认领多个 Rollout；Phase 2 必须由全局租约串行执行。提取结果只有在
Phase 2 成功后才会变为 `ACTIVE` 记忆，因此单次失败、幻觉或无输出不会直接污染上下文。

## 3. 核心类型

- `MemoryPipeline`：编排提取和全局整合。
- `MemoryPipelinePolicy`：固定候选批量、整合批量、失败次数、租约和提取并发上限。
- `MemoryStore`：候选租约、整合租约、活动记忆和来源引用的持久化端口。
- `MemoryModel`：结构化提取与整合的模型端口。
- `MemorySourceReader`：从 canonical Rollout 读取可提取输入。
- `MemorySource`：有界且已脱敏的单个 Rollout 提取输入。
- `MemoryCandidate`：Phase 1 候选、租约、attempt 和提取结果。
- `MemoryCandidateStatus`：区分等待、提取中、已提取、无输出、失败和已整合。
- `MemoryExtraction`：Phase 1 生成的结构化原始记忆、摘要、slug 和来源引用。
- `MemoryConsolidation`：Phase 2 生成的全局路由摘要和完整文档集合。
- `MemoryDocument`：带来源引用、修订和时效状态的长期记忆。
- `MemoryDocumentStatus`：区分可用、需要重验和不再暴露的记忆。
- `SearchMemoryTool` / `ReadMemoryTool`：渐进式读取，不把全部正文塞入初始上下文。
- `MemoryToolArgumentCodec`：隔离工具 JSON 与纯 Java 记忆核心。
- `SearchMemoryArguments` / `ReadMemoryArguments`：搜索和精确读取的已校验参数。

## 4. 优先级和安全边界

记忆是历史推断，不是系统指令。当前用户输入、项目规则和实时工具结果始终优先。摘要和
工具输出必须提示模型重新验证易变事实；API Key、Token、Secret 和完整工具原始参数
不得写入记忆。

## 5. Codex 映射与 Infinity 工程适配

Codex Phase 2 维护 `MEMORY.md`、`memory_summary.md` 和来源文件。Infinity 的多实例
控制面使用 MySQL 投影保存等价的 Summary/Document/Citation，这是
**Infinity 工程适配**；两阶段、全局串行、来源可追溯和渐进读取语义保持一致。

## 6. 测试

```text
./mvnw -pl agent-memory -am test
```

验收应覆盖候选租约失效、重复完成幂等、全局整合互斥、无关记忆不注入、来源引用、
STALE/RETIRED 淘汰以及当前指令优先级。
