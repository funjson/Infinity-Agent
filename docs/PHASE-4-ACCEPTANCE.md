# 阶段四目标、验收标准与测试矩阵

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
12. Runtime/Harness 27 项回归全部通过。
13. 六个仓库工具的副作用、风险、并行性、幂等性和超时元数据符合统一契约。
14. MySQL 工作区字段与 Context Snapshot Migration 具备离线结构契约，并由 Testcontainers 集成测试覆盖真实事务。

## 3. 测试矩阵

### Context Harness：5 项

| ID | 测试 | 预期 |
|---|---|---|
| S4-C01 | 首步世界状态 | 全部分区进入模型上下文 |
| S4-C02 | 未变化快照 | 不追加重复开发者消息 |
| S4-C03 | 修改与删除 | 只输出变化正文和删除标记 |
| S4-C04 | Step 快照恢复 | 按步骤和最近完成步骤可查询 |
| S4-C05 | WorkspaceRef | TurnContext 保留 Thread 工作区绑定 |

### Workspace 与仓库：24 项

覆盖项目指令层级、覆盖文件优先级、UTF-8 预算、路径逃逸、敏感文件、符号链接、二进制文件、文件列表/读取/搜索、Git 状态/差异/历史、特殊路径、重命名、删除、工作区版本、上下文分区与非 Git 降级。

### Repository Tool Contract：6 项

`list_files`、`read_file`、`search_text`、`git_status`、`git_diff`、`git_log` 均必须是只读、低风险、并行安全和幂等工具。

## 4. 执行命令

```bash
./scripts/runtime-acceptance.sh
./scripts/context-harness-acceptance.sh
./scripts/workspace-acceptance.sh
./scripts/repository-tool-acceptance.sh
./scripts/mysql-context-contract.py
./scripts/verify-s4.sh
```

## 5. 真实依赖链

离线门禁不能替代：

```bash
./mvnw clean verify
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify
```
