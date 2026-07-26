# 阶段 12 验收标准

## 1. 代码验收

- `agent-domain`、`agent-runtime` 和 SPI 不依赖 Spring/供应商/数据库；
- Thread 持久化租户，后台任务不依赖 ThreadLocal；
- 跨租户查询失败关闭且不泄漏对象存在性；
- Task 并发准入与释放幂等；
- 模型 Usage 使用稳定 ID 幂等记账；
- Secret 值不进入日志、存储、Rollout、审计和异常；
- Telemetry 不记录 Prompt、源码和工具正文；
- 模型发布必须引用固定 Eval 证据；
- Kubernetes 模板无明文 Secret、宿主 Docker Socket 和 root 容器；
- 模块 README、架构文档和类清单同步。

## 2. 场景用例

| ID | 场景 | 预期 |
|---|---|---|
| S12-01 | 租户 A 创建 Thread | Thread 固定 A |
| S12-02 | 租户 B 查询 A Thread | 返回不可枚举结果 |
| S12-03 | 两节点争抢最后一个配额 | 只有一个获得 Task lease |
| S12-04 | Task 重试释放配额 | 不重复减少计数 |
| S12-05 | Usage 重复上报 | 只计费一次 |
| S12-06 | 达到日 Token/成本限制 | 后续任务拒绝 |
| S12-07 | Secret 租约过期 | 后续解析失败 |
| S12-08 | 日志/Span 扫描 | 不含 Prompt、参数、输出和 Secret |
| S12-09 | Eval 未通过 | 模型版本不能激活 |
| S12-10 | 激活版本故障 | 只能回滚到已通过版本 |
| S12-11 | NetworkPolicy | 默认拒绝，只有明确 egress |
| S12-12 | Worker Pod | non-root、只读且无 Docker Socket |

## 3. 不能伪装成已通过的项目

- 真实身份供应商和 RBAC；
- MySQL 多节点配额竞争；
- OTLP Collector 端到端 Trace；
- Vault/KMS Secret 租约；
- Kubernetes NetworkPolicy 和 Pod Security；
- 真实模型 Token/成本账单对账；
- 供应商终态到 Usage Outbox 的强杀恢复（当前 Outbox 尚未实现）；
- 固定 Evals 的模型升级回归。

这些需要用户在目标基础设施运行。本轮不执行完整测试。
