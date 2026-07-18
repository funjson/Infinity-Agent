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

### Repository Tool Contract：6 项

| ID | 工具 | 预期 |
|---|---|---|
| S4-T01 | `list_files` | 只读、低风险、并行安全、幂等 |
| S4-T02 | `read_file` | 只读、低风险、并行安全、幂等 |
| S4-T03 | `search_text` | 只读、低风险、并行安全、幂等 |
| S4-T04 | `git_status` | 只读、低风险、并行安全、幂等 |
| S4-T05 | `git_diff` | 只读、低风险、并行安全、幂等 |
| S4-T06 | `git_log` | 只读、低风险、并行安全、幂等 |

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

MySQL 集成测试需要验证 V3、V4 Migration、Thread 工作区字段以及 Context Snapshot 事务写入。
