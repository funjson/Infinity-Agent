# tools-repository

## 1. 模块职责

该模块把 `workspace-core` 的只读能力包装为 Agent Tool，向模型公开六个有界工具：

```text
list_files
read_file
search_text
git_status
git_diff
git_log
```

所有工具均声明：

```text
SideEffect = READ_ONLY
Risk = LOW
Parallelism = PARALLEL_SAFE
Idempotency = IDEMPOTENT
```

工具只负责参数解析、工作区解析和结果标准化，不自行修改 Runtime 状态，也不绕过 `ToolCallRuntime` 的账本、超时和取消机制。

## 2. 架构位置

```text
Model Tool Call
      ↓
ToolCallRuntime
      ↓
tools-repository
      ↓
workspace-core
      ↓
受限文件系统 / 固定 Git 只读命令
```

## 3. 包结构与类说明

### support

| 类 | 职责 |
|---|---|
| `ToolArguments` | 使用 Jackson 3 校验模型参数根对象、字符串、整数和布尔字段。 |
| `RepositoryToolSupport` | 统一执行取消检查、Thread 工作区解析和模型可见错误映射。 |

### tool

| 类 | 职责 |
|---|---|
| `ListFilesTool` | 有界列出目录中的文件、目录和符号链接条目。 |
| `ReadFileTool` | 按行读取 UTF-8 文本，使用独立扫描预算定位大文件后部并返回稳定行号。 |
| `SearchTextTool` | 有界搜索普通文本或 RE2 线性时间正则表达式，返回文件路径和行号。 |
| `GitStatusTool` | 返回分支、头提交和工作区文件状态。 |
| `GitDiffTool` | 先逐路径过滤敏感变化，再返回工作树或暂存区的统一差异。 |
| `GitLogTool` | 返回最近提交历史，可限制安全相对路径。 |

## 4. 错误语义

```text
WorkspaceAccessException → 稳定工作区错误码
GitReadException         → GIT_READ_FAILED
IllegalArgumentException → INVALID_ARGUMENTS
```

可预期错误作为 `ToolResult.modelVisibleFailure` 返回模型，以便模型缩小路径、修正参数或改用其他只读工具；不会把宿主机绝对路径、凭证或底层命令暴露给模型。

## 5. 扩展约束

新增仓库工具时必须：

- 只调用 `workspace-core` 的安全能力；
- 提供严格 JSON Schema；
- 声明副作用、风险、并行性、幂等性和超时；
- 不接受任意 Shell 字符串；
- 不扩大 `WorkspaceLimits`；
- 使用中文 Javadoc 解释关键安全分支。

正则模式采用 RE2 语法，不支持反向引用和环视。Git path 参数始终按 literal pathspec
解释；未提供 path 时也不会绕过敏感文件策略直接返回整仓库原始 Diff。
