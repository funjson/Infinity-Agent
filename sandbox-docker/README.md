# sandbox-docker

## 1. 模块职责

本模块实现只在独立 Worker 内运行的 `DockerCliExecutionGateway`，并提供容器内固定
`SandboxPatchEntrypoint`。它是 Infinity 为 Java 与跨进程部署增加的工程适配，不代表 Codex
本地 Runtime 使用 Docker；对应的 Codex 语义是 Sandbox Policy、Unified Exec Process Manager
和 ApplyPatchRuntime。

## 2. 架构位置

```text
Control Plane → Worker HTTP/RPC → DockerCliExecutionGateway → Docker Container
```

Control Plane 不得依赖或实例化本模块。Worker 负责把逻辑 Workspace ID 映射为可信宿主机根目录。

## 3. Docker 安全边界

网关固定添加：

- 由可信 Profile 指定且参与指纹的非 root UID/GID；部署方应配置成对宿主 Workspace 具有预期
  读写权限的账号，禁止使用 root；
- `--cap-drop=ALL`；
- `no-new-privileges`；
- PID、内存、CPU、临时空间和输出上限；
- 根文件系统默认只读；
- `/tmp` 使用 noexec/nosuid tmpfs；
- 网络默认 `none`；
- 仅挂载已登记 Workspace；
- Git 元数据使用只读覆盖挂载，凭证、私钥和 `.env` 使用空挂载遮蔽；
- 敏感路径准入扫描受条目、深度、保护路径数量和整次执行 deadline 约束，任一预算耗尽都失败关闭；
- 不挂载 Docker Socket、Host 凭证或 Host 环境变量。
- 镜像引用必须是不可变 `repo@sha256:...` digest 或 `sha256:...` image ID，不接受 tag。
- stdin、Docker 启动、执行和 stdout/stderr 排空共享请求总 deadline；停止后的清理只允许使用独立
  有界排空窗口，不能调用无限 `join()`。

## 4. 核心类型

- `DockerCliExecutionGateway`：幂等派发、状态、等待、中断和终止。
- `DockerWorkspaceResolver`：逻辑 Workspace ID 到可信根目录的 Worker 内映射。
- `DockerSandboxConfig`：Docker 命令、固定 Patch 入口、I/O 清理窗口、终态保留窗口和 Workspace
  准入预算的管理员配置。
- `BoundedOutputCollector`：持续排空并只保留有界输出。
- `WorkspaceMountProtector`：按固定敏感清单执行有界、失败关闭的挂载准入扫描。
- `PatchMutationCodec`：通过 stdin 传输文件正文，避免命令解释。
- `SandboxPatchEntrypoint`：容器内复核哈希和路径后应用确定变化。

## 5. 执行语义

- 同一 executionId 与同一请求返回已有执行；不同请求使用相同 ID 会被拒绝。
- 进程命令作为 Docker 容器内 argv 执行，不经过 Host Shell。
- Patch 写入前一次性复核全部旧文件；预校验失败时无写入。
- Patch 写入开始后失败返回 `UNKNOWN`，并只报告已经由协议确认的部分变化。
- Agent 取消先发送 SIGINT；Harness 宽限期结束后再发送强制删除容器。
- 已完成结果只保留最近 `maximumRetainedTerminalExecutions` 个明确计数窗口；超过窗口后完整请求、
  输出和结果从内存回收，查询返回不存在。

## 6. 固定 Patch 镜像契约

`SandboxProfile.containerImage` 必须是不可变镜像身份且包含配置的 `patchEntrypoint`。入口从 stdin 读取
`PatchMutationCodec` 协议，并以 20 表示写入前条件失败、21 表示写入后结果不明。
镜像构建需要把本模块及 `execution-spi` 类放入运行时 classpath，并创建固定启动脚本。

## 7. 限制与后续集成

当前执行状态保存在 Worker 内存中，并按配置保留最近 N 个终态。该窗口解决长期运行内存无界增长，
但不提供窗口外或 Worker 重启后的幂等证据：生产接入仍必须在 Worker 服务层增加持久化 execution
ledger，并在 ACK 前写入请求指纹。窗口外重复 executionId 必须由上游持久化账本阻断；本模块不能
声称已具备跨 Worker 重启幂等恢复。

## 8. 测试重点

- Docker argv 不经过 Shell，且固定安全参数完整。
- 同 executionId 幂等和冲突拒绝。
- stdout/stderr 超限后仍持续排空。
- SIGINT 与强制终止作用于整个容器。
- Patch 哈希漂移、符号链接、部分写入和晚到结果。
