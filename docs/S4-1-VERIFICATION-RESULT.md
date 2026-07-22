# S4.1 验收交接记录

> 本文保留 S4.1 当时的验收事实；后续真实流式协议见
> [S4.2 流式语义映射](S4-2-CODEX-STREAMING-MAPPING.md)。

## 1. 验收对象

```text
分支：codex/s4-1-stabilization
版本：0.5.0-SNAPSHOT
Java：21.0.10
Spring Boot：4.1.0
MySQL：8.4.10（Testcontainers）
```

本记录对应尚未提交的工作区，不使用历史 V3/S4 的离线编译桩或补丁分片作为证据。
本轮最后一次代码收口后，按用户要求没有运行 Maven、Docker、MySQL、真实模型或完整源码门禁；
因此本文只记录待执行的正式命令和当前交接边界，不把断电前的运行结果描述成最终验收结论。

## 2. 整仓 Maven 验收（待用户执行）

执行：

```powershell
.\mvnw.cmd -B -ntp clean verify
```

当前状态：未在最终工作区执行。断电前曾运行过较早版本的 Reactor 测试，但后续又修改了
Responses `incomplete` 终止语义、V9 Migration 和相关文档，因此旧数字不再构成最终版本证据。

## 3. MySQL 事务验收（待用户执行）

执行：

```powershell
$env:RUN_MYSQL_TESTS='true'
.\mvnw.cmd -B -ntp -pl store-mysql -am verify
```

当前状态：未在最终工作区执行。正式验收应从空库执行 Flyway V1 至 V9，并覆盖活动任务
原子创建、Steer Inbox、Task Attempt fencing、恢复聚合事务、`RUNNING → UNKNOWN`、旧
Attempt 拒写、模型快照往返、非正常模型响应收口和 V9 重复字段删除。

## 4. 低负载收尾检查

本轮只进行了低负载的文件状态、Migration 序列、过时术语和文档同步检查；收尾后的
`git diff --check` 退出码为 0，`JavaCommentAudit` 通过。Python 3 未安装，因此
`check-source-policy.py` 未执行；源码策略和完整 Maven 门禁仍由下面的正式命令统一裁决，
不能从空白检查、注释检查或静态阅读推导为功能测试已经通过。

本轮没有读取或调用 DeepSeek、GLM 或其他真实供应商 API Key，也没有运行真实供应商请求。

## 5. 未完成能力

以下内容不属于本轮修复，也没有被描述成已经完成：

- 模型流式文本与 Tool Arguments 增量事件；
- Context Compaction、Rollback 与 SSE 断点续传；
- 写工具、审批、Docker Sandbox 与独立 Worker；
- Git Worktree、多 Agent、MCP、Skills 和 PR 交付。

## 6. 验收命令

Windows 正式门禁：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
```

单独执行真实 MySQL 8.4 集成验收：

```powershell
$env:RUN_MYSQL_TESTS='true'
.\mvnw.cmd -B -ntp -pl store-mysql -am verify
```

最终报告必须以这些命令的真实退出码、测试数量和跳过数量为准。
