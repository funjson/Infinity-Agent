# 阶段 12：生产治理与 Codex 边界

## 1. 参考结论

固定 Codex 源码基线：

```text
21db216db05d13713f09189fc44872d22cf47fc4
```

公开 Core 可以验证：

- `AgentControl` 共享 Agent 执行与 Rollout Budget；
- 模型、Tool、Turn 和 Session 有稳定事件与观测边界；
- 权限、Sandbox、Secret 和网络能力不由模型文本决定；
- Agent 行为需要测试和评测。

公开 Core 无法证明 Codex 云产品使用何种多租户表、Kubernetes 拓扑、Secret Broker、计费平台
或模型灰度系统。因此阶段 12 的这些实现全部标为 **Infinity 工程适配**。

## 2. 映射

| 可验证 Codex 语义 | Infinity 实现 | 类型 |
|---|---|---|
| 根树执行限制 | `AgentControl` 根树许可 | 语义映射 |
| Rollout Budget | `GovernancePolicy` Token/成本限制 | 语义扩展 |
| Tool/Model/Turn 事件 | `RuntimeTelemetry` + canonical Rollout | 语义映射 |
| 权限和 Secret 不由模型提升 | `SecretBroker`、Policy、Sandbox | 语义映射 |
| 评测保障变更质量 | 固定 Eval 证据与发布门禁 | 工程适配 |
| 云端多租户 | `TenantRef` + MySQL tenant quota | Infinity 工程适配 |
| 企业成本核算 | 幂等 usage/cost ledger | Infinity 工程适配 |
| Kubernetes | `deploy/kubernetes` 模板 | Infinity 工程适配 |

## 3. 租户隔离

- HTTP 入口只在显式启用时读取租户 Header；
- Header 必须来自上游认证网关，不能单独作为身份凭据；
- `AgentThread.tenantRef` 是后台执行、恢复和用量归属的事实来源；
- Facade 查询在返回对象前校验租户；
- 跨租户查询使用不可枚举错误；
- 配额、用量、评测和审计在数据库中包含 tenant 维度。

当前实现没有自行增加 OAuth、组织目录和 RBAC 产品；这些应由部署环境接入。

## 4. 配额与成本

`ProductionGovernance` 负责：

- 每租户活动任务上限；
- 每日输入/输出 Token 与成本累计；
- Task 最大持续时间与低频截止监视；
- 按模型价格计算成本；
- 稳定 usage ID 防止重试和晚到结果重复计费。

实际供应商 Usage 在模型协议正常终态后上报。一次已经发出的调用可能使累计额度最多超调一次；
缺少供应商预授权和精确 tokenizer 时，不能宣称事前成本完全精确。下一次 Task/调用会被阻止。
幂等键包含 Task、Step、Task attempt 和 Model attempt，避免恢复重采样被误判为同一次调用。
当前尚未增加独立 transactional Usage Outbox，极端强杀窗口可能漏记，因此不能作为财务账本。

任务截止监视器只调用 Runtime 的公开中断入口。它不会直接写 Task 终态或删除正在收口的租约，
因此仍保留取消宽限期、Tool `UNKNOWN` 和单一终态语义。该监视器使用一个固定低频线程，而不是
为每个 Task 创建独立定时 Future。

## 5. Telemetry

`RuntimeTelemetry` 是 Runtime 内部 SPI，`MicrometerRuntimeTelemetry` 在控制面实现：

- 每次模型 attempt 一个 Observation；
- provider/model 使用低基数字段；
- Token 数使用数值观测；
- 错误只记录类型，不记录供应商正文；
- Prompt、源码、工具参数、工具输出和 Secret 不进入 Span。

OTLP 地址由部署配置提供。

## 6. Secret

`SecretBroker` 只提供 Task 绑定的短期租约。基础实现不会持久化值；生产部署必须连接真实
Secret 服务。环境中的 `DEEPSEEK_API_KEY`、`GLM_API_KEY` 只允许真实协议测试按需读取，
不能进入 Git、日志或数据库。

## 7. Evals、发布与回滚

固定 Eval 证据包含模型/Prompt 版本、评测集、结果和时间。只有满足策略的证据才能激活版本；
回滚只指向先前已通过版本。该控制面是 Infinity 生产治理设计，不声称 Codex 开源 Core 存在
相同表或 API。

## 8. 部署

Kubernetes 模板采用：

- 镜像摘要占位而非可变 tag；
- non-root、只读根文件系统、最小 Capability；
- 不自动挂载 ServiceAccount Token；
- 默认拒绝网络；
- 控制面和 Worker 分离；
- 不挂载 Docker Socket。

模板必须按真实数据库、模型、OTLP 和 Secret 平台补齐，不能原样用于生产。
