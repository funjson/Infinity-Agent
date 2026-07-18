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
- 新增 Runtime 27 项、Context Harness 5 项、Workspace 24 项、工具契约 6 项和 MySQL Migration 静态契约门禁。

## 安全强化

- 拒绝绝对路径、父目录跳转、敏感路径、凭证文件和符号链接；
- 文件、搜索、Git 输出、项目指令和上下文均配置硬上限；
- Git 使用固定参数数组和受限环境，不经过 Shell，不接受模型提供子命令；
- 工作区版本指纹包含脏文件和未跟踪文件正文，避免同路径、同长度内容变化逃过漂移检测；
- UTF-8 截断保留完整多字节字符，二进制或非法 UTF-8 文件不会进入模型上下文。

## 未包含

- 文件写入或 `apply_patch`；
- 任意命令执行、构建和测试；
- Docker Sandbox、Policy 和 Approval；
- Git commit、push 和 PR。

这些副作用能力进入阶段五。
