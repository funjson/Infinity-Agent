# Infinity Agent（无限 Agent）

Infinity Agent 是一个使用 Java 21、Spring Boot 4 和 MySQL 构建的多模型通用 Agent Runtime。项目以 OpenAI Codex 公开的 Runtime 设计为主要参考，但保持独立实现；软件工程与代码仓库只是当前第一个落地和验收执行域，不是 Runtime 的能力边界。模型协议、工具能力、执行编排、持久化和控制面通过明确模块边界隔离。

项目不把 Codex 的具体 Rust 类型机械翻译成 Java，也不为“看起来完整”自行发明产品能力。每个核心流程必须能够说明对应的 Codex 参考语义；因 Java、MySQL 或跨进程部署产生的差异，会明确标记为 **Infinity 工程适配**。

## 当前版本

```text
版本：0.5.0-SNAPSHOT
当前工作分支：阶段 4.2 真实流式模型协议
Java：21
Spring Boot：4.1.0
数据库：MySQL 8.4
日志：SLF4J API + 自封装 InfinityLogger + Logback
JSON：Jackson 3（tools.jackson.*）
```

V3 没有盲目增加 Agent 功能，而是把 V2 的验证型代码重构为后续阶段可持续演进的工程基线：

- 修正 Spring Boot 4 的 Jackson 3 `JsonMapper` 使用方式；
- Runtime 从单一平铺包拆分为 API、Submission、Scheduler、Harness、Step、Tool、Recovery 等职责包；
- 新增独立 `infinity-common-logging` 模块和 Logback MDC 规范；
- 所有主源码命名类型、显式构造器和方法（包括核心私有方法）均使用中文 Javadoc；
- Harness、任务调度、Steer、工具派发、并行栅栏、中断和恢复的关键分支均增加中文设计注释；
- 每个 Maven 模块提供中文 `README.md`，包含模块职责、核心流程和类清单；
- 保持并扩展 Agent Runtime/Harness 确定性验收。

## 模块

| 模块 | 职责 | 文档 |
|---|---|---|
| `infinity-common-logging` | 安全日志门面、MDC 和 Logback 上下文 | [模块说明](infinity-common-logging/README.md) |
| `agent-domain` | Thread、Turn、Task、Step、Transcript、Tool Ledger | [模块说明](agent-domain/README.md) |
| `model-spi` | Provider 无关模型请求、消息、输出和异常 | [模块说明](model-spi/README.md) |
| `tool-spi` | 工具定义、副作用、并行性、幂等性和结果 | [模块说明](tool-spi/README.md) |
| `agent-runtime` | Submission、Scheduler、Harness、Step、Tool 和 Recovery | [模块说明](agent-runtime/README.md) |
| `model-fake` | 确定性和脚本化测试模型 | [模块说明](model-fake/README.md) |
| `model-openai` | OpenAI Responses 与 Chat Completions 双协议适配 | [模块说明](model-openai/README.md) |
| `workspace-core` | 安全工作区、AGENTS.md、文件/Git 只读能力和仓库上下文快照 | [模块说明](workspace-core/README.md) |
| `tools-repository` | 六个受控代码仓库只读 Agent Tool | [模块说明](tools-repository/README.md) |
| `store-mysql` | MySQL 状态、Lease、工具账本和输入队列 | [模块说明](store-mysql/README.md) |
| `control-plane` | Spring Boot 4 API、Bean 组装、启动恢复和 Logback | [模块说明](control-plane/README.md) |

核心依赖方向：

```text
control-plane
  ├── agent-runtime
  ├── model-openai
  ├── workspace-core / tools-repository
  └── store-mysql

tools-repository
  ├── tool-spi
  ├── workspace-core
  └── Jackson 3

agent-runtime
  ├── infinity-common-logging
  ├── agent-domain
  ├── model-spi
  └── tool-spi
```

`agent-domain`、`model-spi` 和 `tool-spi` 不依赖 Spring。`agent-runtime` 不依赖 MySQL Driver、Spring Boot 或具体模型厂商 SDK。

## 阶段三能力

阶段三新增官方 OpenAI Java SDK 适配层，并保持 Runtime 与厂商协议解耦：

- OpenAI 与兼容 Responses API 的服务使用 `OpenAiResponsesModelGateway`；
- DeepSeek、GLM、Kimi 等兼容服务使用 `OpenAiChatCompletionsModelGateway`；
- `RoutingModelGateway` 按 Thread 的 `providerId` 选择具体协议；
- SDK 内置重试关闭，由 Agent Runtime 统一执行重试、退避和审计；
- Responses reasoning 与显式开启的 Chat `reasoning_content` 作为 Provider State 有序持久化和回放；
- API Key 不进入日志、Transcript 或异常摘要。

阶段 4.2 在同步协议基线之上增加了 Responses 与 Chat Completions 的真实流式入口；
同步网关仍通过同一类型化事件契约进入 Runtime。`model-fake` 只用于测试，不会在生产
控制面中充当无配置回退。

详细范围和验收标准见 [阶段三验收文档](docs/PHASE-3-ACCEPTANCE.md)。


## 阶段四能力

阶段四在已有 Runtime 和模型双协议 Adapter 之上加入 Context Harness 与安全仓库探索：

- Thread 绑定逻辑 `WorkspaceRef`，领域层不保存宿主机绝对路径；
- `WorkspaceRegistry` 由控制面登记真实根目录和默认工作目录；
- 路径解析拒绝绝对路径、`..`、敏感目录、凭证文件和符号链接逃逸；
- `ProjectInstructionLoader` 从项目根到当前目录加载 `AGENTS.override.md`、`AGENTS.md` 和后备文件；
- `list_files`、`read_file`、`search_text`、`git_status`、`git_diff`、`git_log` 全部有界且只读；
- `RepositoryContextService` 构建安全边界、工作区、项目指令、Git 状态和工具说明五个稳定分区；
- 每个 Step 在模型请求前持久化精确 `WorldStateSnapshot`；
- 首步全量注入，后续步骤只注入变化或删除的 Section；
- MySQL 保存 Step 快照和有序分区，支持中断恢复和漂移判断。

详细范围和测试矩阵见 [阶段四验收文档](docs/PHASE-4-ACCEPTANCE.md) 与 [Codex Context Harness 对齐分析](docs/CODEX-CONTEXT-HARNESS-ALIGNMENT.md)。

## 阶段 4.2 能力

阶段 4.2 把模型调用从“等待完整对象返回”调整为 Runtime 主动拉取的类型化事件流：

- `ModelTextDelta` 与 `ModelToolArgumentsDelta` 只用于实时观察，不写入 Transcript；
- Responses `output_item.done` 映射为权威 `ModelOutputItemCompleted`；
- Responses `response.completed/failed/incomplete` 映射为一次 sampling 的明确终态；
- Chat Completions 没有 item-done 边界，必须读到 `finish_reason` 并完整结束物理流后再合成完成项；
- 物理 EOF 不能替代协议终态，异常断流按可重试传输失败处理；
- 取消信号会主动关闭 SDK 流，避免阻塞读取只能等待网络超时；
- 观察器异常被安全隔离，不能触发重复模型请求；
- 非正常 sampling 只保留完成文本与 Provider State，不派发该响应中的工具调用。

Codex 在 Responses `OutputItemDone` 后即可记录输出并启动工具 Future。Infinity 当前为保持
Chat 兼容协议、MySQL 事务和跨进程恢复语义一致，会先拉取到 sampling 终态，再原子写入
同一响应的完成项并派发工具。这是明确的 **Infinity 工程适配**，不是 Codex 原生实现。

详细语义与差异见 [S4.2 Codex 流式语义映射](docs/S4-2-CODEX-STREAMING-MAPPING.md)。

## Runtime 主流程

```text
用户输入
   ↓
SessionSubmissionLoop
   ├── 活动任务存在：Steer
   └── 无活动任务：创建 Turn / Task
                         ↓
                  AgentTaskScheduler
                  Lease / Heartbeat
                         ↓
                    AgentHarness
                         ↓
                RegularSessionTask
                         ↓
        StepContextSnapshot → 持久化 WorldState → ModelInvocationRuntime
                         ↓
       Typed Model Stream → 完成项/终态裁决 → ModelStep
                         ↓
                    ToolCallRuntime
       PLANNED → RUNNING → Terminal / UNKNOWN
                         ↓
       按模型调用顺序回填 Tool Result
                         ↓
                 下一 Step 或终结
```

详细设计见 [agent-runtime/README.md](agent-runtime/README.md)、
[Codex Runtime 对齐分析](docs/CODEX-RUNTIME-ALIGNMENT.md) 与
[S4.1 Codex 参考语义映射](docs/S4-1-CODEX-SEMANTICS-MAPPING.md)。

## S4.1 真实工程验收

S4.1 不扩展产品能力，而是把 Codex 的单 Active Turn、SessionTask 终结和中断恢复语义落实为可验证的 Java/MySQL 一致性边界：

- `createActiveTask` 在一个事务中创建 Turn、Task、生命周期 Item 和 `active_task_id`；
- Task 创建不预捕获动态 Workspace Revision；首个 `prepareModelStep` 才原子写入实际 Step、World State、`CONTEXT → USER`，保持 Codex 的首次采样顺序；
- Task attempt 作为 Transcript、Item、Step、Tool 与 Lease 的 fencing token，模型供应商重试使用独立 model attempt；
- Steer 使用持久化 `PENDING → CLAIMED → APPLIED` 收件箱，并在成功终结前再次检查；
- `finalizeTask` 原子收口 Task、Turn、Thread 与终态 Item，同时释放 Active Turn 槽位；
- MySQL Lease 与周期恢复扫描是 Infinity 多进程部署适配，不描述成 Codex 本地 Runtime 的原生组件。

S4.1 已删除伪造第三方 API 的离线编译桩。正式入口只执行源码规范检查、中文 Javadoc 检查和真实 Maven `clean verify`：

```text
Windows：powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
Linux/macOS：bash scripts/verify-s4.sh
```

原有 Runtime、Context Harness、Workspace 和 Repository Tool 场景已经接入 JUnit/Surefire；任一断言失败都会使 Maven Reactor 失败。详细规则见 [S4.1 工程构建与验收门禁](docs/S4-1-BUILD-ACCEPTANCE.md)。

MySQL Testcontainers 需要显式启用，并与默认构建结果分别报告：

```bash
# 全量 Maven 测试
./mvnw -B -ntp clean verify

# MySQL Testcontainers 集成测试
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify

# 启动 MySQL
docker compose up -d mysql

# 启动控制面
./mvnw -pl control-plane -am spring-boot:run
```

## 文档

- [阶段四交付清单](DELIVERY-S4.md)
- [S4.1 工程构建与验收门禁](docs/S4-1-BUILD-ACCEPTANCE.md)
- [S4.1 Codex 参考语义与 Infinity 映射](docs/S4-1-CODEX-SEMANTICS-MAPPING.md)
- [S4.1 验收交接记录](docs/S4-1-VERIFICATION-RESULT.md)
- [S4.2 Codex 流式语义映射](docs/S4-2-CODEX-STREAMING-MAPPING.md)
- [S4.2 验收标准与测试矩阵](docs/S4-2-ACCEPTANCE.md)
- [S4.2 验收交接记录](docs/S4-2-VERIFICATION-RESULT.md)
- [阶段四验收标准](docs/PHASE-4-ACCEPTANCE.md)
- [阶段四变更记录](docs/CHANGELOG-S4.md)
- [Codex Context Harness 对齐分析](docs/CODEX-CONTEXT-HARNESS-ALIGNMENT.md)
- [阶段三交付清单](DELIVERY-S3.md)
- [V3 交付清单](DELIVERY-V3.md)
- [V3 变更记录](docs/CHANGELOG-V3.md)
- [V2 到 V3 迁移说明](docs/MIGRATION-V2-V3.md)
- [V3 验收标准与结果](docs/V3-ACCEPTANCE.md)
- [工程编码规范](docs/CODE-STYLE.md)
- [后续阶段路线图](docs/ROADMAP.md)
