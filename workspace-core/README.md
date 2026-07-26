# workspace-core

## 1. 模块职责

该模块实现阶段四的工作区与 Context Harness 基础能力，负责：

- 将管理员配置的真实目录登记为逻辑工作区；
- 把 Thread 绑定到工作区标识和相对工作目录；
- 拒绝绝对路径、父目录跳转、敏感目录、凭证文件和符号链接逃逸；
- 按项目根目录到当前目录发现 `AGENTS.md` 层级；
- 对文本读取输出、行号定位扫描、目录遍历、搜索和 Git 输出分别实施硬预算；
- 捕获分区化仓库世界状态并生成可解释差异。

该模块不依赖 Spring，也不执行文件写入、任意 Shell、网络请求或 Git 变更命令。

## 2. 架构位置

```text
control-plane
    │
    ├── WorkspaceRegistry / ThreadWorkspaceResolver
    ├── RepositoryContextService
    └── tools-repository
                 │
                 ▼
            workspace-core
```

## 3. 核心流程

```text
Thread.WorkspaceRef
       ↓
WorkspaceRegistry
       ↓
WorkspaceDescriptor
       ↓
ProjectInstructionLoader ─── AGENTS.override.md / AGENTS.md
       ↓
GitReadService ───────────── status / diff / log / revision
       ↓
RepositoryContextService
       ↓
RepositoryContextSnapshot
       ↓
稳定 Section ID + 比较状态 + 模型文本 + Hash
```

首次模型采样使用完整快照；后续采样只使用发生变化的分区。仓库正文和项目指令始终按不可信外部数据处理，不能提升工具权限。

## 4. 包结构与核心类

### config

| 类 | 职责 |
|---|---|
| `WorkspaceLimits` | 定义项目指令、文件输出、文件扫描、搜索、Git 输出和上下文差异的硬上限。 |

### model

| 类 | 职责 |
|---|---|
| `WorkspaceDefinition` | 保存管理员登记的逻辑工作区、真实根目录和使用 `/` 的默认逻辑工作目录。 |
| `WorkspaceRegistry` | 解析逻辑工作区并拒绝重复标识、越界目录和符号链接；允许受信任控制面幂等登记和恢复临时 Worktree。 |
| `WorkspaceDescriptor` | 保存一次 Thread 使用的可信真实路径，以及固定使用 `/` 的跨平台逻辑工作目录。 |
| `ThreadWorkspaceResolver` | 按 Thread 标识解析工作区的基础设施端口。 |
| `WorkspaceFileEntry` | 文件列表中的相对路径、类型和大小。 |
| `WorkspaceFileType` | 区分普通文件、目录和符号链接。 |

### path

| 类 | 职责 |
|---|---|
| `WorkspacePathPolicy` | 定义 `.git`、`.ssh`、`.env`、私钥等默认拒绝路径。 |
| `WorkspacePathResolver` | 统一执行相对路径、真实边界、敏感路径和符号链接校验；以 `NOFOLLOW_LINKS` 打开文件并复验文件身份。 |
| `WorkspaceAccessFailure` | 工作区拒绝原因的稳定枚举。 |
| `WorkspaceAccessException` | 可转换为模型可见工具错误的工作区异常。 |

### instruction

| 类 | 职责 |
|---|---|
| `ProjectInstructionLoader` | 从项目根到当前目录逐层加载项目指令，并实施总字节预算。 |
| `ProjectInstructionDocument` | 保存单个项目指令的来源、正文、截断状态和指纹。 |
| `ProjectInstructionSet` | 渲染带来源边界的项目指令，并生成比较状态。 |

每一层目录只采用一个指令文件，优先级为：

```text
AGENTS.override.md
    >
AGENTS.md
    >
配置的后备文件名
```

### file

| 类 | 职责 |
|---|---|
| `BinaryFileDetector` | 通过空字节和严格 UTF-8 解码识别二进制文件。 |
| `WorkspaceFileService` | 提供有界文件列表、可定位大文件后部的带行号读取和 RE2 线性时间文本搜索。 |
| `FileListResult` | 保存文件列表和条目预算截断状态。 |
| `FileReadResult` | 保存带行号内容及字节、行数截断原因。 |
| `TextSearchRequest` | 描述搜索文本、路径、大小写、RE2 安全正则和结果上限。 |
| `TextSearchHit` | 保存命中文件、真实行号和有界行文本。 |
| `TextSearchResult` | 保存命中集合、扫描文件数和截断状态。 |

### git

| 类 | 职责 |
|---|---|
| `GitReadService` | 通过固定参数数组执行 status、diff、log 和工作区版本计算，并校验 Git 元数据与对象目录边界。 |
| `GitCommandResult` | 保存 Git 退出码、有界展示输出、截断标记和完整输出 SHA-256。 |
| `GitStatusSnapshot` | 保存分支、头提交、文件状态和快照指纹。 |
| `GitStatusEntry` | 精确保留 porcelain NUL 路径，并在模型展示时转义控制字符。 |
| `GitChangeKind` | 归一化新增、修改、删除、重命名、冲突和未跟踪状态。 |
| `GitLogEntry` | 保存提交标识、作者、时间和主题。 |
| `GitLogResult` | 保存最近提交集合和截断状态。 |
| `GitReadException` | Git 只读命令失败或输出异常。 |

Git 命令不经过 Shell，不接受模型提供子命令或选项，并执行以下安全处理：

- 清理继承的全部 `GIT_*` 环境变量，再写入固定只读环境；
- 对模型路径启用 `--literal-pathspecs`，禁止 pathspec magic 改变查询范围；
- 验证工作树、git-dir、common-dir、objects 和 alternates 均位于登记边界内；
- 无 path 的 `git_diff` 先解析 NUL 变化路径并过滤敏感文件，再生成正文；
- 重命名或复制任一端敏感时同时排除两端。

当前登记边界必须同时覆盖工作树和它使用的 Git 公共元数据。普通 linked worktree 如果只把
worktree 目录登记为根，而 common-dir 仍位于外部主仓库，会被关闭失败。完整 Worktree 生命周期
将在后续由可信 `WorkspaceManager` 统一登记工作树与公共元数据边界；现阶段不会通过放宽路径校验
来伪装成已经支持该拓扑。

### context

| 类 | 职责 |
|---|---|
| `RepositoryContextService` | 编译安全边界、工作区、项目指令、Git 状态和工具说明。 |
| `RepositoryContextSnapshot` | 保存有序上下文分区、工作区版本、整体指纹和截断状态。 |
| `RepositoryContextSection` | 保存稳定分区标识、比较状态、模型文本和分区指纹。 |
| `RepositoryContextDiff` | 保存前后快照的有序分区差异。 |
| `ContextChange` | 描述一个分区的前后指纹变化。 |
| `ContextChangeKind` | 区分新增、修改和删除。 |
| `Utf8Text` | 在不切断多字节字符的前提下实施 UTF-8 字节预算。 |
| `WorkspaceHashing` | 提供稳定 SHA-256 指纹。 |

## 5. 安全不变量

1. 模型只能传入相对于当前工作目录的路径。
2. 路径规范化前后都不能越过工作区根目录。
3. 已存在路径的任一段都不能是符号链接。
4. `.git`、凭证文件、私钥和真实 `.env` 默认不可见。
5. 文件内容、搜索结果、Git 输出和项目指令都有系统级上限。
6. 项目指令可以规定工程流程，但不能改变权限、审批或系统策略。
7. 非 Git 目录可以继续使用文件工具；Git 工具会返回明确失败。
8. 正则搜索只接受 RE2 线性时间语法，不退回 JDK 回溯正则引擎。
   RE2J 是 Infinity Agent 在 Java 技术栈中的安全适配，用于约束现有文本搜索的正则
   执行时间；Codex 参考实现更偏向固定的 file-search/`rg` 语义，本项目不把 RE2J
   描述为 Codex 原生依赖。
9. 文件路径在打开前后复验；该措施缩小 TOCTOU 窗口，但不替代操作系统沙箱。
10. Linked worktree 的公共 Git 元数据必须位于同一个管理员登记边界；仅登记工作树目录不构成完整 Worktree 支持。

## 6. 验收

```bash
./scripts/workspace-acceptance.sh
```

该验收覆盖路径逃逸、敏感 Diff、literal pathspec、外部 Git 元数据、符号链接、项目指令层级、UTF-8 截断、大文件后部读取、RE2 正则预算、Git 状态与历史、工作区版本和上下文差异。
