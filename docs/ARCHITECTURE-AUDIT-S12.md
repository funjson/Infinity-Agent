# Infinity Agent 阶段 12 全局架构审计

## 1. 审计范围

本次审计覆盖阶段 1—12 的 Runtime、Context、Execution、Rollout、Goal、Compaction、Memory、
Tool/Skill/MCP、Subagent 和生产治理。Codex 参考固定为提交
`21db216db05d13713f09189fc44872d22cf47fc4`。

审计目标不是证明 Infinity 与 Codex 产品等价，而是确认：

1. 已实现概念能解释其 Codex 参考语义；
2. 工程适配被明确标注；
3. 没有为完整度自由增加虚假能力；
4. Java 实现没有不必要复制 Rust async 和类型层级。

## 2. 对齐结论

| 领域 | 结论 | 主要差异 |
|---|---|---|
| Submission / Steer / Interrupt | 已对齐核心顺序语义 | MySQL fencing 是工程适配 |
| SessionTask / Harness | 已对齐生命周期外壳 | Java 组合类名不同 |
| Step / Tool Harness | 已对齐采样、工具和终态边界 | Infinity 等 sampling terminal 后派发 |
| Cancellation / Recovery | 已对齐失败关闭语义 | Lease/UNKNOWN 表是工程适配 |
| Context / AGENTS.md | 已对齐分层和低信任边界 | Java 仓库服务实现不同 |
| Rollout / Replay | 已对齐追加事实与重建思路 | MySQL canonical sequence 是适配 |
| Goal / Plan | 已对齐工具驱动状态 | 未增加语义完成合同 |
| Compaction | 已对齐安全点、replacement history | 跨供应商 local fallback |
| Memory | 已对齐两阶段和渐进读取思路 | MySQL 文档结构是适配 |
| Tool / Skill / MCP | 已对齐渐进暴露和统一 Tool Runtime | Web/RAG 仅真实 Provider SPI |
| Subagent | 已对齐 v2 六工具和根树控制 | Worktree 与历史片段是适配 |
| ReviewTask | 已对齐独立 SessionTask 与只读工具 | 结构化 Finding 未完成 |
| 生产治理 | 部分语义映射 | 多租户/K8s/计费均为适配 |

## 3. 复杂度与异步审计

### 3.1 保留的异步边界

- `SessionSubmissionLoop`：每个 Thread 一个串行队列，Future 只表达提交回执；
- `AgentTaskScheduler`：Task 生命周期和中断需要独立执行句柄；
- 模型流与 Worker：外部 I/O 必须可取消；
- `SubagentRuntime.start`：子 Agent 生命周期天然跨越当前工具调用。

这些异步边界有明确的并发或生命周期理由，不能简单改成同步阻塞整个控制面。

### 3.2 已避免或已简化

- 协作六工具复用一个参数化 `ControlTool`，不建立六套重复适配类；
- `wait_agent` 和子代理容量等待使用同步、可取消工具线程，不增加 Future/调度器；
- `ReviewSessionTask` 只作为 Codex 对应的独立生命周期类型，执行复用可靠
  `RegularSessionTask`，不复制 Agent Loop；
- Telemetry 和 Usage 通过小型 Runtime SPI 注入，不让 Micrometer/治理依赖进入 Runtime；
- Worktree 重启恢复复用持久化节点，不增加第二套工作区状态机。
- 任务截止时间使用一个低频 `GovernanceDeadlineMonitor`，不为每个 Task 创建定时 Future；
  中断仍通过原有 Runtime/Harness 收口。

### 3.3 仍需关注但本轮不宜重构

- `RegularSessionTask` 承担采样、持久化、工具批次和终态收口，方法较长；下一轮可以按真实
  Codex sampling/tool/finalization 边界提取私有协作者，但不能先拆出只有一次调用的空壳类；
- `RunTurnCommand` 与 `SteerTurnCommand` 都校验输入文本。前者是新 Turn 协议，后者包含
  expected Turn fencing，当前重复属于边界校验，不建议为减少数行代码引入通用命令基类；
- Facade、Runtime、Domain 的校验看似重复，实际分别承担租户/API 边界、聚合存在性和领域
  不变量。只有同一层重复读取才应删除；
- `ControlPlaneSubagentRuntime` 当前把结构化父历史编译成文本片段。应在模型 SPI 支持跨供应商
  sanitized items 后替换，而不是增加另一套临时 DTO。

## 4. 发现并修复的问题

- 子代理 Worktree 只登记在内存，控制面重启后 Thread 无法解析：增加
  `CollaborationStore.listAll` 与 `SubagentWorkspace.restore`；
- 子代理并发达到上限被直接标记失败：改为可取消背压等待；
- 中断后的晚到完成仍可能重复写父 Mailbox：终态 CAS 失败后直接忽略；
- 内存 Mailbox 存在未使用的去重集合：删除，避免双重状态源；
- Review 原先只能使用普通任务类型：增加 `TaskKind.REVIEW` 和只读目录过滤；
- 模型用量监听和 Telemetry 原先容易把基础设施依赖带入 Runtime：改为 SPI。
- 模型用量幂等键原先未包含 Task attempt，恢复后同 Step 重新采样可能被误判为重复：
  幂等键补充 Task attempt 和 Model attempt。

## 5. 明确未完成或不能声称的能力

- 不具备 Codex 产品级云控制面、IDE/App UI 和容器调度等价实现；
- Review 结构化 Finding 尚未进入统一模型输出；
- 子代理 Worktree 结果整合由宿主交付层处理；
- PR/CI 只有真实 MCP/连接器存在时可用；
- 多租户 Header 不等于认证，必须接上游身份系统；
- Token/成本无法在没有精确 tokenizer 和供应商预授权时做到零超调；
- 模型终态用量当前通过幂等监听器立即写入治理表，但尚未形成独立 transactional outbox；
  极端的“供应商已完成、治理存储写入前进程强杀”仍可能漏记一次调用，生产计费前必须补齐
  可恢复 Usage Outbox；
- Deep Research 不是 Context Source SPI 本身，当前未实现专门研究编排；
- 阶段 11/12 尚未完成真实 MySQL、模型、Secret、OTLP 和 Kubernetes 场景验收。

## 6. 后续优化优先级

1. 生产计费前增加持久化 Usage Outbox，并用 Task/Step/Task attempt/Model attempt 恢复对账；
2. 执行阶段 11/12 真实场景测试，验证 Worktree/配额/恢复，而不是继续拆类；
3. 为 Review 增加 Provider 无关结构化 Finding，并保持文本回退；
4. 基于真实 profile 决定是否拆分 `RegularSessionTask` 热点；
5. 增加跨供应商结构化历史 fork；
6. 接入真实认证、Secret 服务和固定 Evals；
7. 只有确定部署需要时再完善 Kubernetes 调度，不预建微服务平台。
