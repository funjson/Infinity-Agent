# Infinity Agent（无限 Agent）

Infinity Agent 是一个使用 Java 21、Spring Boot 4 和 MySQL 构建的多模型 Coding Agent Runtime。项目以 OpenAI Codex 的公开 Runtime 设计为对齐参考，但保持独立实现；模型协议、工具能力、执行编排、持久化和控制面通过明确模块边界隔离。

## 当前版本

```text
版本：0.5.0-SNAPSHOT
交付：阶段四 Context Harness 与代码仓库只读能力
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
  ├── model-fake / model-openai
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
- API Key 不进入日志、Transcript 或异常摘要。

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
        StepContextSnapshot → 持久化 WorldState → Model Sampling
                         ↓
                    ToolCallRuntime
       PLANNED → RUNNING → Terminal / UNKNOWN
                         ↓
       按模型调用顺序回填 Tool Result
                         ↓
                 下一 Step 或终结
```

详细设计见 [agent-runtime/README.md](agent-runtime/README.md) 和 [Codex Runtime 对齐分析](docs/CODEX-RUNTIME-ALIGNMENT.md)。

## 阶段四离线验收

当前环境不需要 Maven Central、Docker、MySQL 或真实模型即可执行核心门禁：

```bash
./scripts/verify-s4.sh
```

门禁包含：

1. Maven POM 和模块 README 检查；
2. Spring Boot 4/Jackson 3 import 检查；
3. 基于 JDK 语法树的中文 Javadoc 门禁，覆盖所有命名类型、显式构造器和方法；
4. 模板化注释、无意义复述注释和英文孤立注释检查；
5. 禁止 `System.out`、`System.err`、`System.getLogger` 和业务模块直接使用 `LoggerFactory`；
6. Java 21 `-Xlint:all -Werror` 核心编译；
7. 27 项 Runtime/Harness 回归验收；
8. 5 项 Context Harness 快照与恢复验收；
9. 24 项工作区、项目指令、文件、Git 与上下文验收；
10. 6 个仓库只读工具元数据与契约验收；
11. MySQL 工作区字段与 Context Snapshot Migration 离线契约验收；
12. Spring、JDBC、Jackson 外部 API 编译桩下的全量主源码编译；
13. JUnit、MockMvc、Flyway 和 Testcontainers 编译桩下的全量测试源码编译。

## 当前交付环境验证状态

| 验收项 | 结果 |
|---|---|
| 阶段四源码策略门禁 | 通过 |
| JDK 语法树中文 Javadoc 门禁 | 通过 |
| Java 21 核心模块离线编译 | 通过 |
| Runtime/Harness 回归测试 | 27/27 通过 |
| Context Harness 验收 | 5/5 通过 |
| 工作区与仓库只读验收 | 24/24 通过 |
| 仓库只读工具契约验收 | 6/6 通过 |
| MySQL Context Migration 离线契约 | 通过 |
| Store 与控制面全量主源码离线编译 | 通过 |
| 全部测试源码离线编译 | 通过 |
| Maven 真实依赖构建 | 未执行；当前环境无法解析 `dlcdn.apache.org` |
| Docker/MySQL/Testcontainers | 未执行；当前环境未安装 Docker |

离线编译用于验证包路径、Java 语法、模块引用和关键外部 API 签名；测试源码离线编译同样只验证编译契约，不执行 JUnit、MockMvc、MySQL 或 Testcontainers，因此不能替代真实运行验收。阶段四的完整门禁输出与环境限制分别见 `docs/S4-VERIFICATION-RESULT.txt`、`docs/S4-MAVEN-ENVIRONMENT.txt` 和 `docs/S4-DOCKER-ENVIRONMENT.txt`。

## Maven 与 MySQL 验收

```bash
# 全量 Maven 测试
./mvnw clean verify

# MySQL Testcontainers 集成测试
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify

# 启动 MySQL
docker compose up -d mysql

# 启动控制面
./mvnw -pl control-plane -am spring-boot:run
```

## 文档

- [阶段四交付清单](DELIVERY-S4.md)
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
