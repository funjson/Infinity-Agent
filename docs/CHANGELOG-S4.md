# Infinity Agent 阶段四变更记录

## 版本

```text
0.5.0-SNAPSHOT
```

## 新增

- 新增 `workspace-core`，提供逻辑工作区、安全路径、项目指令、文件/Git 只读能力与仓库上下文快照；
- 新增 `tools-repository`，提供六个只读、低风险、并行安全且幂等的仓库工具；
- 新增 `WorkspaceRef`，使 Thread 仅保存逻辑工作区和相对工作目录；
- 新增分区化 `WorldStateSnapshot`、`WorldStateDiff` 和 Step 精确快照持久化；
- 新增 MySQL V3/V4 Migration，保存 Thread 工作区和有序 Context Section；
- 新增 Spring Boot 工作区注册、仓库工具装配和真实 `RepositoryWorldStateProvider`；
- Runtime 场景新增跨 JVM START 竞争、`MAX_OUTPUT/FAILED` 收口和模型混合输出顺序回归；
  Context Harness、Workspace、工具契约和 MySQL Migration 门禁继续保留。具体数量以测试入口实际枚举为准。
- 非正常模型响应只保留已完成文本与 Provider State，禁止执行同一响应的 Tool Call，并通过 `finalizeModelResponseFailure` 原子终结 Step/Task/Turn/Thread，避免崩溃恢复重新采样。

## 安全强化

- 拒绝绝对路径、父目录跳转、敏感路径、凭证文件和符号链接；
- 文件、搜索、Git 输出、项目指令和上下文均配置硬上限；
- Git 使用固定参数数组和受限环境，不经过 Shell，不接受模型提供子命令；
- 工作区版本指纹包含脏文件和未跟踪文件正文，避免同路径、同长度内容变化逃过漂移检测；
- UTF-8 截断保留完整多字节字符，二进制或非法 UTF-8 文件不会进入模型上下文。

## S4.1 语义修正

- 删除 Task 与 TurnContext 中未参与后续裁决的初始工作区修订，避免 Task 创建和真实 Step 重复捕获世界状态；
- 动态 Workspace Revision 只由模型采样前的 `WorldStateSnapshot` 产生，并随 `AgentStep` 持久化；
- 未完成 Step 恢复继续以该 Step 的世界状态哈希、Workspace Revision 和工具目录校验当前环境；
- 新增 Flyway V9 删除重复列，已发布的 V2 Migration 保持不可变。

## S4.2 真实流式模型协议

- 新增 `ModelResponseStream` 拉取契约，区分瞬时 delta、权威完成项和 sampling 终态；
- Responses `output_item.done` 映射为完整输出项，完成项按 `output_index` 稳定排序；
- Chat 在 `finish_reason + EOF` 后合成完成项，并独立拼接 `reasoning_content`；
- 新增 `AsyncSdkEventCursor`，使用 SDK 异步流和有界队列支持建流与读取阶段取消；
- `CancellationSignal` 增加可解除资源关闭回调；
- 观察器异常和资源关闭异常使用安全日志，不触发供应商重试或覆盖 sampling 结果；
- 非正常终态显式携带允许保留的非工具输出，不让同一响应的 Tool Call 跨过派发边界；
- 修复文本、工具调用和 Provider State 在 Transcript 中被分类重排的问题；
- `streaming` 与 Chat Wire Profile 纳入无凭证配置指纹；
- 新增 S4.2 语义映射、验收矩阵和取消/流裁决定向测试源码。

本轮按用户要求不执行完整测试；不能把上述测试源码描述为已经通过。

## 未包含

- 文件写入或 `apply_patch`；
- 任意命令执行、构建和测试；
- Docker Sandbox、Policy 和 Approval；
- Git commit、push 和 PR。

这些副作用能力进入阶段五。
