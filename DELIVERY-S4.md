# Infinity Agent 阶段四交付清单

> 本文件记录阶段四原始交付范围。原“离线确定性验收”数字不等同于真实 Maven、MySQL 或并发故障验收；当前工程门禁以 `docs/S4-1-BUILD-ACCEPTANCE.md` 为准。
>
> S4.2 在该只读执行域之上增强模型传输与 Runtime 消费语义，不改变阶段四的工具权限边界。
> 详细范围见 `docs/S4-2-CODEX-STREAMING-MAPPING.md` 与 `docs/S4-2-ACCEPTANCE.md`。

## 1. 版本

```text
版本：0.5.0-SNAPSHOT
Java：21
Spring Boot：4.1.0
数据库：MySQL 8.4
阶段：Context Harness 与代码仓库只读能力
```

## 2. 新增模块

```text
workspace-core/
tools-repository/
```

## 3. 核心交付

- Thread 的 `WorkspaceRef` 逻辑绑定；
- 工作区注册表、相对工作目录和安全显示路径；
- 绝对路径、父目录跳转、敏感文件和符号链接逃逸防护；
- `AGENTS.override.md`、`AGENTS.md` 和后备文件层级加载；
- 文件列表、带行号读取和文本搜索；
- Git status、diff、log 和工作区版本；
- 稳定世界状态 Section、首步全量注入和后续差异注入；
- Step 世界状态快照持久化与恢复；
- MySQL V3、V4 Context Migration，以及 S4.1 新增的 V5 至 V9 Runtime durability、Provider State、模型快照、可信基础指令与重复字段清理；
- 六个代码仓库只读 Agent Tool；
- Spring Boot 工作区配置和 HTTP Thread 绑定。

## 4. 不包含内容

阶段四不包含：

- 文件创建、修改或删除；
- `apply_patch`；
- Shell、构建和测试执行；
- Docker Sandbox Worker；
- Git commit、push 或 PR；
- 网络访问。

这些副作用能力必须在后续阶段经过 Policy、Approval 和 Sandbox 才能加入。

## 4.1 S4.2 协议增强

S4.2 新增 Responses/Chat 的真实流式模型入口、类型化完成项与终态、异步 SDK 取消游标、
异常终态工具隔离和输出全局顺序保持。模型 delta 当前只进入 Runtime 内部观察器，控制面
尚未把它作为可恢复 SSE 协议提供给 HTTP 客户端；客户端断线续传仍属于后续 Rollout/Outbox
阶段。本轮按用户要求未运行完整 Maven 测试，验收状态以实际执行结果为准。

## 5. 验收命令

```bash
bash scripts/verify-s4.sh
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

## 6. 历史离线场景数量

```text
Runtime/Harness：27 项
Context Harness：5 项
Workspace/Repository：24 项
Workspace 安全回归：10 项（其中 literal pathspec 文件名用例在 Windows 条件跳过）
Repository Tool Contract：6 项
MySQL Context Migration Contract：1 项
```

上述数字只描述原始场景入口包含的检查数量。S4.1 已将场景入口接入 JUnit/Surefire，并为
V5 至 V9 迁移与事务路径补充 Testcontainers 集成场景；本轮最终变更后按用户要求没有重新运行。
只有真实 Maven 生命周期及明确启用的 MySQL 集成测试成功后，才能分别记录为通过。


## 7. 交付边界说明

阶段四以只读 Context Harness 为边界。所有仓库正文、Git 输出和项目指令均作为不可信输入进入模型上下文；它们不能修改系统权限、绕过工作区边界，也不能触发宿主机命令执行。写文件、构建和测试执行将在阶段五进入 Policy、Approval 和 Docker Execution Harness。
