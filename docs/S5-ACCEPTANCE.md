# 阶段 5 验收标准与测试矩阵

## 1. 验收原则

阶段 5 只有在真实 Maven、MySQL、Worker、Docker 和 fixture 仓库场景均执行后，才能声明完成
功能验收。源码扫描、编译通过或使用 Fake Gateway 的测试不能替代 Docker 安全边界与真实副作用
测试。

本文编写时没有执行完整阶段 5 测试，因此下表描述的是“必须通过的验收 Case”，不是本轮已通过
报告。执行结果应另写带日期、环境和失败详情的验证记录，不得回填猜测结果。

状态约定：

- `代码落点已存在`：仓库已有对应实现或测试源码，仍需实际运行；
- `集成待验证`：需要多模块或基础设施场景验证；
- `当前限制`：当前实现明确不提供该能力。

## 2. 代码与架构门禁

| ID | Case | 期望结果 | 当前说明 |
|---|---|---|---|
| S5-01 | 控制面执行边界 | `control-plane` 不依赖 `sandbox-docker`，工具类不直接使用 `ProcessBuilder` 或文件写 API | 代码落点已存在 |
| S5-02 | 模块依赖方向 | Runtime 只依赖 SPI、Policy 和工具抽象；Worker 才依赖 Docker 实现 | 代码落点已存在 |
| S5-03 | 中文注释、README 与安全日志 | 新类型、状态和关键分支有中文说明；日志不含命令、Patch、源码、输出或 Secret | 集成待验证 |
| S5-04 | Flyway 单向升级 | 只新增 V12 Approval Migration，不修改历史 Migration | 代码落点已存在 |

## 3. Policy 与 Approval

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S5-05 | 三态策略 | 分别提交低风险只读、明确禁止和需要人工批准的调用 | 得到 `ALLOW`、`DENY`、`ASK`，且只有 ALLOW 可以派发 |
| S5-06 | NEVER 模式 | 调用原本需要人工审批的网络或外部写入 | 直接拒绝，不创建无法完成的待审批请求 |
| S5-07 | 批次审批屏障 | 同一模型响应先含可执行工具，后含需要审批工具 | 整批授权完成前不提交任何 Future，兄弟工具无副作用 |
| S5-08 | 审批幂等 | 使用同一 Request ID 重试保存和决定 | 完全相同事实返回既有结果；冲突决定失败关闭 |
| S5-09 | 审批围栏 | 决定后改变参数哈希、Workspace Revision、Profile 指纹或 Task Attempt | 旧审批不可复用，必须重新决策或拒绝 |
| S5-10 | 审批等待资源 | 任务进入 `WAITING_APPROVAL` | 不占用 Worker、容器和等待用户的 Java 执行线程 |
| S5-11 | 审批恢复 | 批准、拒绝和取消同一待审批调用 | 批准恢复相同 Task Attempt；拒绝形成模型可见失败；取消按 Turn 语义收口 |

## 4. Apply Patch

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S5-12 | Patch 语法 | Add、Update、Delete、Move 与多文件 Patch | 解析为稳定变化，原始顺序和内容保持正确 |
| S5-13 | Patch 原子预检 | 后一个文件路径越界、旧内容不匹配或符号链接 | 整次请求不派发，前面文件无修改 |
| S5-14 | Worker 二次校验 | 控制面预检后、Worker 写入前文件发生变化 | 哈希不匹配，写入前失败且无部分修改 |
| S5-15 | 写入中故障 | Patch 已开始写入后容器或入口异常 | 返回 `UNKNOWN`；只报告协议能确认的已应用变化 |
| S5-16 | 敏感路径 | 访问 `.git`、凭证文件、绝对路径或 `..` | 控制面与 Worker 均失败关闭 |

## 5. 进程、并行、取消与恢复

| ID | Case | 场景 | 期望结果 |
|---|---|---|---|
| S5-17 | 结构化 argv | 参数含空格、引号、管道字符和命令替换文本 | 作为原始 argv 传入，不由 Host Shell 解释 |
| S5-18 | 并行安全工具 | 两个 `PARALLEL_SAFE` 调用 | 执行区间真实重叠，结果仍按模型 Call 顺序回传 |
| S5-19 | 排他屏障 | 并行调用之间插入 `EXCLUSIVE` | 排他调用等待已有共享调用，并阻止新共享调用进入 |
| S5-20 | 稳定 executionId | 网络重试相同请求 | Worker 不启动第二个容器，返回既有回执/结果 |
| S5-21 | executionId 冲突 | 相同 ID 携带不同请求指纹 | 在启动容器前拒绝 |
| S5-22 | 协作式取消 | 运行中发送 interrupt | 先发送协作式信号并等待宽限期，随后才允许强制删除容器 |
| S5-23 | 超时与晚到成功 | 超时终态写入后旧执行返回成功 | CAS 失败，晚到成功不能覆盖 `FAILED/UNKNOWN` |
| S5-24 | Worker 失联 | 已确认派发后 Worker 进程不可达 | 非幂等执行进入 `UNKNOWN`，不自动重放 |
| S5-25 | 输出洪泛 | 进程持续写出超过上限的数据 | 持续排空避免死锁，只保留有界预览，不写结构化日志 |
| S5-25A | 输入与总截止时间 | stdin 超限、命令不读取 stdin、输出流不关闭或准入扫描过慢 | 输入在启动前拒绝；准入、启动、写入、运行和排空共享总 deadline；无法收口时为 UNKNOWN |
| S5-25B | Worker 终态窗口 | 连续完成超过配置数量的执行 | 只保留最近 N 个终态，旧请求和输出被回收；窗口外不宣称幂等 |

## 6. Docker 安全边界

以下 Case 必须连接真实 Docker Engine，不能只断言命令字符串：

| ID | Case | 期望结果 |
|---|---|---|
| S5-26 | 默认网络关闭 | 容器无法访问外网和宿主机服务 |
| S5-27 | Workspace 外读取/写入 | 宿主机非挂载目录不可见且不可写 |
| S5-28 | Secret 隔离 | Host 环境变量、SSH/AWS/Kubernetes 凭证和 Docker Socket 不可见 |
| S5-29 | Git 元数据保护 | `.git` 不可修改，普通 Workspace 文件按 Profile 可写 |
| S5-30 | 资源限制 | CPU、内存、PID、临时空间和超时限制真实生效 |
| S5-31 | 非 root 与 capability | 容器进程不是 root，不能提权或获得已删除 capability |
| S5-32 | 进程组终止 | 命令派生子进程后取消/超时 | 容器及其全部子进程终止，无残留进程 |
| S5-32A | 不可变镜像与运行身份 | 使用 tag、root UID/GID 或双方不同 UID/GID | tag/root 在启动前拒绝；UID/GID、镜像 digest 和输入边界变化导致 Profile 指纹不一致 |
| S5-32B | Workspace 保护预算 | 超深、超大或含大量敏感路径的仓库 | 条目、深度、保护路径或总 deadline 超限均失败关闭，不跳过余下敏感检查 |

## 7. Turn Diff

| ID | Case | 期望结果 |
|---|---|---|
| S5-33 | 精确 Patch 聚合 | 连续 Update、Add 后 Delete、Move 链 | 输出相对本 Turn 首次状态的净变化 |
| S5-34 | Task/Turn 隔离 | 不同 Task 或 Turn 修改同名路径 | Tracker 状态互不污染 |
| S5-35 | 非精确变化 | `exact=false`、结果不确定或执行 `exec_process` | 单向进入 `INVALIDATED`，清空旧差异和源码缓存 |
| S5-36 | 失效后继续 Patch | INVALIDATED 后再收到精确 Delta | 仍保持 INVALIDATED，不能恢复成“精确” |
| S5-37 | 最终查询 | 查询 `EMPTY`、`EXACT`、`INVALIDATED` | API 明确区分三种状态，不把失效当成空变化 |

## 8. 端到端场景

| ID | Case | 期望结果 |
|---|---|---|
| S5-38 | 修复 fixture Bug | Agent 读取失败测试、Patch、在 Docker 运行测试、再根据结果修复 | 测试通过，最终差异只含本 Turn 精确修改 |
| S5-39 | 高风险命令 | 模型请求删除、联网或外部写入 | 在派发前询问或拒绝；未经批准不创建容器 |
| S5-40 | Control Plane 重启 | Worker 已运行时重启控制面 | 通过 executionId 查询；不能确定时进入 UNKNOWN，不重复外部副作用 |

## 9. 当前明确限制

- Worker execution ledger 仍是进程内状态，只保留最近 N 个终态查询窗口；S5-40 不能证明 Worker
  自身重启或窗口外的幂等恢复；
- Unified Exec 的后台会话和 stdin 续写尚未实现；
- Turn Diff 尚未持久化；
- 独立 `run_tests`、`run_build` Tool 尚未定义，目前通过 `exec_process` 表达；
- 在上述限制解除并完成真实 Docker Case 前，阶段 5 不应标记为“生产验收完成”。

## 10. 建议验收命令

真实 Maven 门禁：

```powershell
.\mvnw.cmd -B -ntp -T1 -pl execution-spi,policy-engine,tools-execution,sandbox-docker,worker,control-plane -am verify
```

完整项目门禁仍以仓库 `AGENTS.md` 指定的真实 `clean verify` 脚本为准。Docker、MySQL 和
fixture 场景需要在具备对应基础设施的环境中另行执行并记录；本轮未执行这些测试。
