# Codex Context Harness 对齐分析

## 1. 对齐目标

阶段四对齐的是 Codex 的上下文生命周期和工作区安全思想，而不是仅增加若干文件读取函数。

公开源码显示，Codex 将上下文分为两层：

```text
TurnContext
    └── 一个用户轮次内相对稳定的模型、环境、权限和工作目录

StepContext
    └── 每次模型采样请求使用的精确环境、工具目录、MCP 和 AGENTS.md 快照
```

Infinity Agent 对应为：

```text
TurnContextSnapshot
    └── 模型、预算、并行策略、WorkspaceRef、初始版本

StepContextSnapshot
    └── ToolCatalogSnapshot + WorldStateSnapshot + 综合指纹
```

## 2. 世界状态分区

Codex 使用稳定 Section ID 保存模型可见状态的比较快照，能够进行首轮全量渲染和后续差异渲染。Infinity Agent 阶段四实现五个稳定分区：

```text
security-boundary
workspace
project-instructions
git-status
repository-tools
```

每个分区分别保存：

```text
sectionId
comparisonState
modelContext
hash
```

`comparisonState` 用于恢复和变化判断，`modelContext` 是当前需要提供给模型的文本。两者分开，避免为了判断变化而依赖不可控的自然语言比较。

## 3. Step 前持久化

执行顺序为：

```text
捕获 StepContextSnapshot
    ↓
插入 AgentStep
    ↓
持久化 WorldStateSnapshot 和有序 Section
    ↓
与上一个完成步骤比较
    ↓
把变化分区追加到 Transcript
    ↓
构建模型请求
```

这样进程即使在远程模型请求期间崩溃，也能恢复该 Step 实际观察到的环境和项目指令，而不是用重启后的新状态冒充旧请求状态。

## 4. AGENTS.md 发现

项目指令从最近 Git 项目根目录到当前工作目录逐层发现，不越过工作区根目录。每一层只选择一个文件：

```text
AGENTS.override.md
    >
AGENTS.md
    >
配置后备文件
```

所有文档共享总字节预算，记录来源、截断状态和指纹。项目指令被标记为工作区范围内的工程规则，但不能提升文件、网络、命令或外部系统权限。

## 5. Steer 与上下文安全点

阶段二已经实现 Steer 输入队列。阶段四保持同一原则：

- 只在模型采样步骤边界吸收 Steer；
- 一次模型请求使用固定 StepContext；
- 工具批次执行期间不修改当前步骤的模型可见上下文；
- 下一步骤重新捕获工作区版本和世界状态差异。

## 6. 与 Codex 的当前差异

阶段四尚未实现：

- Skills、插件和 MCP 工具快照；
- 多执行环境；
- 自动上下文压缩；
- Shell 环境快照；
- 写权限和网络权限世界状态；
- Turn Diff 的文件修改展示。

当前实现为后续能力预留了稳定 Section、Step 快照和持久化扩展点，不会把这些未完成能力描述为已经复刻。
