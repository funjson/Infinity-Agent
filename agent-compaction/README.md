# agent-compaction

## 1. 模块职责

本模块实现 Codex `compact.rs`、`compact_remote.rs` 和 Auto Compact Window 所表达的
运行时语义：在模型采样安全点计算上下文预算，把较旧且边界完整的历史交给压缩器，
再以原子 Replacement History 替换模型可见前缀。

## 2. 架构位置

```text
RegularSessionTask 安全点
        ↓
ContextCompactionService
        ├── CompactionTokenEstimator
        ├── ContextCompactor
        └── CompactionStore
```

`agent-compaction` 不依赖 Spring、MySQL 或具体模型供应商。Runtime 传入当前 Task
冻结的模型信息；基础设施提供压缩模型适配器和持久化实现。

## 3. 核心流程

1. 估算当前模型可见历史 Token；
2. 达到阈值后选择不会拆开 Tool Call/Tool Result 的旧历史前缀；
3. 调用 Local 或 Remote `ContextCompactor`；
4. 校验摘要非空且大小受限；
5. 以 `expectedVisibleHead` 和 Task attempt 为栅栏安装 Replacement History；
6. 原始 canonical Rollout 永不删除，后续请求只读取“摘要 + 未压缩尾部”。

压缩失败不会先隐藏旧历史；只有模型输出完成且存储事务成功时，替换才生效。

## 4. 核心类型

- `ContextCompactionService`：预算判定、边界选择、重试和安装编排。
- `CompactionPolicy`：触发阈值、保留尾部、摘要上限及重试次数。
- `CompactionMode`：区分本地摘要与具备原生协议时的远端压缩。
- `CompactionRequest`：把待压缩前缀、保留尾部、模型信息和模式交给适配器。
- `CompactionResult`：保存摘要、压缩器模式和可审计的输入/输出预算。
- `ContextCompactor`：Local/Remote 压缩策略端口。
- `CompactionStore`：原子安装和读取已生效压缩记录的持久化端口。
- `CompactionRecord`：一次已经安装的 Replacement History 事实。
- `CompactionContext`：固定 Thread、Task、attempt、模型窗口与当前可见历史。
- `CompactionDisposition`：明确本次未触发、已安装或失败回退。
- `CompactionTokenEstimator`：定义保守 Token 估算端口，避免 Runtime 依赖供应商 SDK。

## 5. Codex 映射与工程适配

- `CompactionMode.LOCAL` 对应 Codex 本地摘要压缩；
- `CompactionMode.REMOTE` 对应 Codex 产品后端 `/responses/compact`；
- 公共多模型 API 没有统一 Remote Compaction 协议，Infinity 只定义真实适配端口，
  未配置远端能力时显式回退 Local，不把普通 Chat Completion 冒充远端压缩；
- MySQL 可见性投影是 **Infinity 工程适配**，canonical Rollout 仍是恢复事实源。

## 6. 限制与测试

压缩属于模型调用，不保证语义无损。验收必须覆盖目标、约束、失败、验证结果和未完成
事项保留，以及多次压缩、工具配对和失败回退。执行：

```text
./mvnw -pl agent-compaction -am test
```
