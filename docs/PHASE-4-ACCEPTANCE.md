# 阶段四目标、验收标准与测试矩阵

> 本文主体记录阶段四 Context Harness。阶段 4.2 的真实流式模型协议使用独立矩阵：
> [S4.2 真实流式模型协议验收标准](S4-2-ACCEPTANCE.md)。

## 1. 阶段目标

阶段四建立 Context Harness 和代码仓库只读闭环：

```text
Thread 绑定工作区
    ↓
加载层级项目指令
    ↓
捕获 Git 与安全世界状态
    ↓
持久化 Step 快照
    ↓
模型调用只读仓库工具
    ↓
下一 Step 只接收变化上下文
```

## 2. 验收标准

1. Thread 只保存逻辑工作区和相对目录，不保存宿主机绝对路径。
2. 未登记工作区、绝对路径、父目录跳转、敏感文件和符号链接均被拒绝。
3. 项目指令按根目录到当前目录加载，同层覆盖文件优先。
4. 项目指令、文件、搜索、Git 输出和上下文都有硬上限。
5. 文本读取返回文件路径和稳定行号；二进制文件不进入模型上下文。
6. Git 能读取 status、diff、log，但模型不能提供任意 Git 子命令或 Shell。
7. 每个 Step 在模型请求前保存完整世界状态快照。
8. 首步注入完整世界状态；后续只注入新增、修改或删除分区。
9. 进程恢复可以按 Step 查询快照，并取得任务最近完成步骤快照。
10. 非 Git 目录仍能使用文件工具，世界状态提供明确 `NO_GIT` 标记。
11. 六个仓库工具均为只读、低风险、并行安全和幂等。
12. Runtime/Harness 场景回归全部通过；具体数量以测试入口实际枚举为准。
13. 六个仓库工具的副作用、风险、并行性、幂等性和超时元数据符合统一契约。
14. MySQL 工作区字段与 Context Snapshot Migration 通过静态契约检查，并由 Testcontainers 集成测试覆盖真实事务。
15. Git 元数据、敏感 Diff、literal pathspec、大文件后部读取和正则最坏执行时间由独立安全回归测试覆盖。
16. `MAX_OUTPUT/FAILED` 响应只保留已完成文本与 Provider State，不执行该响应工具，不默认重试，并原子终结 Step/Task/Turn/Thread。

## 3. 测试矩阵

### Context Harness：5 项

| ID | 测试 | 预期 |
|---|---|---|
| S4-C01 | 首步世界状态 | 全部分区进入模型上下文 |
| S4-C02 | 未变化快照 | 不追加重复的上下文型 User 消息 |
| S4-C03 | 修改与删除 | 只输出变化正文和删除标记 |
| S4-C04 | Step 快照恢复 | 按步骤和最近完成步骤可查询 |
| S4-C05 | WorkspaceRef | TurnContext 保留 Thread 工作区绑定 |

### Workspace 与仓库：24 项

| ID | 测试 | 预期 |
|---|---|---|
| S4-W01 | 项目指令层级 | 从项目根到当前目录有序加载 |
| S4-W02 | 同层覆盖 | `AGENTS.override.md` 优先于 `AGENTS.md` |
| S4-W03 | 后备指令文件 | 无标准文件时加载配置的后备文件 |
| S4-W04 | 指令字节预算 | 按 UTF-8 边界安全截断 |
| S4-W05 | 绝对路径 | 拒绝 |
| S4-W06 | 父目录跳转 | 拒绝 |
| S4-W07 | 敏感文件与目录 | `.env`、`.git` 等均拒绝 |
| S4-W08 | 符号链接逃逸 | 拒绝 |
| S4-W09 | UTF-8 文件截断 | 中文字符不被截断成替换字符 |
| S4-W10 | 二进制文件 | 模型不可见 |
| S4-W11 | 文件列表 | 有界、稳定排序且返回路径可回用 |
| S4-W12 | 文件读取 | 返回稳定行号并遵守行数上限 |
| S4-W13 | 文本搜索 | 遵守文件数、文件字节数和命中数预算 |
| S4-W14 | Git 状态 | 返回分支、头提交和变化路径 |
| S4-W15 | Git 状态输出截断 | 超出展示上限的尾部变化仍会改变完整输出指纹 |
| S4-W16 | Git 特殊路径 | 精确保留实际路径，模型展示转义控制字符 |
| S4-W17 | Git 重命名 | porcelain `-z` 正确还原当前路径和原路径 |
| S4-W18 | Git 删除差异 | 已删除路径仍可读取差异 |
| S4-W19 | Git 历史 | 返回结构化最近提交 |
| S4-W20 | 工作区版本 | 同路径未跟踪文件正文变化更新指纹 |
| S4-W21 | 仓库上下文分区 | 生成五个稳定且有序的安全分区 |
| S4-W22 | 上下文硬预算 | 所有分区总字节数不超过上限 |
| S4-W23 | 上下文差异 | 只报告发生变化的分区 |
| S4-W24 | 非 Git 工作目录 | 文件能力可用，Git 世界状态降级为 `NO_GIT` |

### Workspace 安全回归：10 项

| ID | 测试 | 预期 |
|---|---|---|
| S4-S01 | 逻辑路径 | 所有模型可见路径统一使用 `/` |
| S4-S02 | 整仓 Diff 敏感文件 | 未提供 path 时仍过滤凭证与敏感路径 |
| S4-S03 | 敏感路径重命名 | 原路径或新路径敏感时排除整个变化 |
| S4-S04 | Git literal pathspec | 模型路径不能启用 pathspec magic；Windows 因文件名限制条件跳过 |
| S4-S05 | 外部 Git 元数据 | git-dir/common-dir/objects 越过登记边界时拒绝 |
| S4-S06 | 外部对象替代目录 | alternates 越过登记边界时拒绝 |
| S4-S07 | 大文件后部读取 | 输出窗口不在文件前部时仍返回真实行号 |
| S4-S08 | 定位扫描预算 | 超出独立扫描上限时返回明确边界错误 |
| S4-S09 | 正则最坏执行时间 | RE2 语义避免 JDK 回溯正则的灾难性路径 |
| S4-S10 | 不支持的正则特性 | 反向引用、环视等非 RE2 语法被明确拒绝 |

### Repository Tool Contract：6 项

| ID | 工具 | 预期 |
|---|---|---|
| S4-T01 | `list_files` | 只读、低风险、并行安全、幂等 |
| S4-T02 | `read_file` | 只读、低风险、并行安全、幂等 |
| S4-T03 | `search_text` | 只读、低风险、并行安全、幂等 |
| S4-T04 | `git_status` | 只读、低风险、并行安全、幂等 |
| S4-T05 | `git_diff` | 只读、低风险、并行安全、幂等 |
| S4-T06 | `git_log` | 只读、低风险、并行安全、幂等 |

### S4.1 控制面输入协议

| ID | 测试 | 预期 |
|---|---|---|
| S4-A01 | 精确模型准入 | 未登记 `ModelRef` 在 Workspace 与 Store mutation 前拒绝 |
| S4-A02 | 异步提交 | `/turns` 返回 202 回执，生产协议不存在 `/turns:run` |
| S4-A03 | Start/Steer 输入上限 | 共用 `RunTurnCommand`，拒绝后无 Turn/Task/Transcript/Inbox/Item 变化 |
| S4-A04 | 输入错误载荷 | 稳定返回 `input_required/input_too_large`、`actual_chars/max_chars`，不回显正文 |
| S4-A05 | 安全异常映射 | 模型、工作区、状态冲突、容量和意外异常不回传内部异常消息 |
| S4-A06 | 字段长度 | DTO、`ModelRef`、`WorkspaceRef` 与 MySQL VARCHAR 长度一致 |
| S4-A07 | 跨 JVM START/STEER 竞争 | 两个节点并发提交得到一个 `STARTED` 和一个 `STEERED`，只创建一个 Turn/Task；普通持久化异常不得转为 Steer |

### S4.1 中断请求原子性

Codex 的参考语义是取消令牌只接受一次取消，并由 Session 在协作式退出或强制终止后发布一个
权威中断终态。以下 task attempt、审计 Item 和数据库事务是 **Infinity 工程适配**，用于把该
顺序扩展到多 JVM，而不是声明 Codex 使用同名状态或持久化结构。

| ID | 测试 | 预期 |
|---|---|---|
| S4-I01 | 内存 Store 并发与重复中断 | 两个线程竞争得到一个 `REQUESTED` 和一个 `ALREADY_REQUESTED`；再次请求仍幂等，Task=`INTERRUPTING` 且只有一条 `TASK_CANCELLATION_REQUESTED` |
| S4-I02 | 中断 attempt fencing | 恢复接管后的旧 attempt 返回 `LOST_RACE`，不能改变 Task 或补写取消审计事实 |

### S4.1 FINAL_READY 原子收口

`FINAL_READY` 与原子收口是 **Infinity 工程适配**：用于在 Java 多线程、MySQL 和进程恢复
场景中保留 Codex“sampling 完成后再统一结束 Turn”的顺序，不声明 Codex 存在同名状态。

| ID | 测试 | 预期 |
|---|---|---|
| S4-FR01 | 最终响应正常路径 | 输出批次先进入 FINAL_READY；Step、任务进度、Task/Turn/Thread 与完成 Item 在一个聚合事务中收口 |
| S4-FR02 | 最终响应与 Steer 竞争 | Steer 先提交时 Step 仍完成但 Task 保持 RUNNING 并继续采样；最终响应先提交时 Steer 被拒绝，不存在半完成状态 |
| S4-FR03 | FINAL_READY 崩溃恢复 | 恢复器使用持久化文本并进入原子收口，不再次调用模型 |
| S4-FR04 | 旧 attempt 晚到 | 恢复接管后的旧执行者返回 LOST_RACE，不能完成 Step 或推进 lastCompletedStep |

### S4.1 非正常模型响应收口

Codex 的 Responses SSE 处理会先交付已完成 Output Item，但只有 `response.completed`
形成正常采样终点；`response.failed`、`response.incomplete` 或在 completed 前断流均不作为
完整响应继续工具执行。Infinity 使用单一 MySQL 聚合事务完成跨进程收口，
该事务是 **Infinity 工程适配**。

| ID | 测试 | 预期 |
|---|---|---|
| S4-MR01 | MAX_OUTPUT 响应 | 已完成文本与 Provider State 持久化；工具调用不进入 Transcript 和 Tool Ledger；返回 `MODEL_MAX_OUTPUT_REACHED` |
| S4-MR02 | FAILED 响应 | 已完成非工具事实保留；工具不执行；返回 `MODEL_RESPONSE_FAILED` |
| S4-MR03 | 默认重试语义 | 两种终态均只采样一次，不被当作传输错误重试 |
| S4-MR04 | 崩溃窗口 | 安全输出、FAILED Step、Task/Turn/Thread 终态与错误 Item 在一个原子边界提交；提交后直接重启不会重新采样 |
| S4-MR05 | Responses incomplete reason | 仅 `max_output_tokens` 映射 `MAX_OUTPUT`；`content_filter`、缺失或未知 reason 失败关闭且不暴露输出 |

### S4.1 Turn 模型快照与恢复兼容性

Codex 的 `TurnContext` 在 Turn 启动时固定模型与 Provider 语义，`SessionMeta` 还保存恢复需要的
base instructions。Infinity Agent 为支持 Java 控制面跨进程恢复，将包含可信基础指令但不含 Provider
凭证的等价语义持久化为 `TaskModelSnapshot`；这是 **Infinity 工程适配**，不是对 Codex 存储实现的声明。

| ID | 测试 | 预期 |
|---|---|---|
| S4-RM01 | 相同模型配置恢复 | 使用任务创建时保存的模型快照重建 Turn 模型语义 |
| S4-RM02 | 协议、基础指令、能力、协议配置或路由漂移 | 恢复前稳定分类为 `MODEL_CONFIGURATION_DRIFT`，不领取 Recovery Lease |
| S4-RM03 | 模型配置已删除 | 恢复前稳定分类为 `MODEL_CONFIGURATION_DRIFT`，不调用模型供应商 |
| S4-RM04 | 历史任务没有模型快照 | 采用 fail-closed，不用当前配置猜测旧 Turn 语义 |
| S4-RM05 | 仅 API Key 轮换 | 路由指纹保持不变，不被误判为任务语义漂移 |
| S4-RM06 | MySQL 快照往返 | Flyway V8 后完整快照按原文持久化并恢复，数据库和日志均不含 API Key |
| S4-RM07 | 基础指令漂移 | 正文发生任意变化时分类为 `BASE_INSTRUCTIONS_CHANGED`，不领取 Lease、不调用供应商 |
| S4-RM08 | 安全摘要与指纹 | `TaskModelSnapshot/ModelInfo/ModelRequest.toString()` 不含基础指令或消息正文；指纹只含基础指令 SHA-256，正文变化仍改变指纹 |
| S4-RM09 | Responses 与 Chat 映射 | Responses 使用顶层 `instructions`；Chat 按显式 Profile 使用 `system` 或 `developer` 消息，且都位于普通历史之前 |
| S4-RM10 | 控制面配置门禁 | 启用模型但缺少 `base-instructions` 时 Spring Boot 装配失败；配置摘要不泄露正文 |

### S4.1 MySQL Runtime durability 集成场景

该场景只在显式启用 Testcontainers 时执行，使用真实 MySQL 8.4：

| ID | 测试 | 预期 |
|---|---|---|
| S4-M01 | Flyway V1 至 V9 | 空库完整迁移成功，V5 外键、V6 恢复 Item、V7 模型快照、V8 基础指令约束与 V9 重复 Task 工作区修订删除可由 MySQL 实际执行；历史 V2 不被回改 |
| S4-M02 | Active Turn 原子创建 | Turn、Task、Item 与 `active_task_id` 同事务提交；首条 Context/User 由 `prepareModelStep` 原子写入 |
| S4-M03 | 同 Thread 竞争任务 | 两个真实数据库线程同时竞争时只有一个 `createActiveTask` 成功；失败方收到 `ActiveTaskConflictException`，条件 Steer 成功且不留下第二个 Turn/Task |
| S4-M04 | Lease Owner 竞争 | 第二 Owner 不能获得已持有任务的 Lease |
| S4-M05 | Steer 收件箱 | 输入原子入队并按状态应用，不丢失待处理输入 |
| S4-M06 | 恢复聚合事务 | 直接调用 `beginTaskRecovery` 即完成 Task/未完成 Step/Tool Ledger 的新 attempt 接管、`RUNNING → UNKNOWN`、Turn/Thread=`RECOVERING` 与 `RECOVERY_STARTED` 追加；测试不得预先手工改写工具状态，旧 attempt 写入必须失败 |
| S4-M07 | 非法工具参数 | 原始参数以文本保真，数据库不会先做 JSON 解析而丢失模型可见错误 |
| S4-M08 | 聚合终结 | `finalizeTask` 原子收口失败、中断等 Task/Turn/Thread 终态；`finalizeFinalResponse` 额外原子完成 FINAL_READY Step 和任务进度，并释放 `active_task_id` |
| S4-M09 | 终态竞争 | 相同终结命令再次执行返回 `LOST_RACE`，不能覆盖既有终态 |
| S4-M10 | FINAL_READY 与 Steer 行锁竞争 | 两个真实数据库线程竞争时只形成“Step 完成后继续输入”或“聚合完成后拒绝输入”之一 |
| S4-M11 | FINAL_READY attempt fencing | 恢复接管后旧 attempt 不能完成最终 Step、推进进度或终结聚合 |
| S4-M12 | 基础指令原文往返 | 多行可信基础指令按原文写入与恢复；V8 前任务不得用当前配置回填后继续执行 |
| S4-M13 | 并发与重复中断原子性 | 两个真实数据库线程竞争得到一个 `REQUESTED` 和一个 `ALREADY_REQUESTED`；状态与唯一取消 Item 同事务提交，重复请求幂等，旧 attempt 被 fencing |
| S4-M14 | 非正常模型响应聚合 | `finalizeModelResponseFailure` 同事务提交安全输出、FAILED Step/Task/Turn/Thread 与 ERROR Item；不写工具调用，恢复扫描不再返回该任务，重复收口返回 `LOST_RACE` |

## 4. 执行命令

```bash
bash scripts/verify-s4.sh
```

Windows 使用：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
```

原有场景入口已接入 JUnit/Surefire。单项脚本也通过 Maven 运行对应 Test，不再以手工 `javac/java` 或外部 API 编译桩作为验收结果。

## 5. 真实依赖链

MySQL 容器测试需要额外显式启用：

```bash
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

MySQL 集成测试需要验证 Migration、Thread 工作区字段以及 Context Snapshot 事务写入。是否实际启动容器必须在验收报告中单独记录；测试源码编译或静态 SQL 检查不能替代该结论。
