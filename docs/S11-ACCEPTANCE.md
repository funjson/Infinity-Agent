# 阶段 11 验收标准

## 1. 目标

验证 Subagent 树、协作工具、独立工作区、ReviewTask 和恢复边界。阶段 11 不以“多个线程同时
运行”作为验收，而要求父子关系、历史、消息、并发、取消和终态事实可解释。

## 2. 代码验收

- `agent-collaboration` 不依赖 Spring Boot、MySQL 和模型供应商；
- 六个协作工具全部经过普通 Tool Harness；
- 子代理创建完整 `AgentThread`，不在父 Runtime 内调用普通函数代替；
- 每个子代理拥有独立 `WorkspaceRef`；
- Worktree 路径只由受信任配置和 child Thread ID 推导；
- 控制面重启可以从持久化节点恢复工作区注册；
- REVIEW 任务只获得只读、非协作工具；
- 所有新类型、方法、状态竞争和失败语义有中文注释；
- 模块 README 与类型清单一致。

## 3. 场景用例

| ID | 场景 | 预期 |
|---|---|---|
| S11-01 | 根 Agent 创建子代理 | 独立 Thread、路径和工作区 |
| S11-02 | 重复 task path | 持久化原子拒绝 |
| S11-03 | 超过最大深度/总量 | 创建前失败关闭 |
| S11-04 | 达到执行并发上限 | 可取消等待，容量释放后运行 |
| S11-05 | `send_message` 给空闲 Agent | 只写 Mailbox，不启动 Turn |
| S11-06 | `followup_task` 给活动 Agent | 使用 expected Turn Steer |
| S11-07 | `followup_task` 给空闲 Agent | 创建新 Turn |
| S11-08 | `wait_agent` | 只返回游标、数量和类型 |
| S11-09 | 根树外投递 | 拒绝且不泄漏目标是否存在 |
| S11-10 | 中断与完成竞争 | 只有一个终态，晚到完成不覆盖 |
| S11-11 | 控制面重启 | Worktree 注册恢复，继续使用原目录 |
| S11-12 | Worktree 缺失 | 启动失败关闭，不回退父目录 |
| S11-13 | REVIEW 尝试写工具 | 工具目录中不可见 |
| S11-14 | 父历史 fork | none/all/last N 边界正确 |
| S11-15 | Secret/Provider State fork | 不进入子代理低信任历史 |

## 4. 真实环境验收

以下必须在用户环境执行，不能由内存测试或源码扫描代替：

- MySQL 两个控制面并发 reserve/acquire；
- 进程强杀后执行许可和 Worktree 恢复；
- Git Worktree 创建、冲突、缺失和手工清理；
- DeepSeek/GLM 子代理实际 Tool Loop；
- ReviewTask 对真实变更的只读审查；
- 父 Agent 对多个子代理结果的人工审查和交付。

本轮只完成实现和低负载编译检查，不声明上述场景已经通过。
