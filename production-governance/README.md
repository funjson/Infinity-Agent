# production-governance

## 1. 模块职责

该模块承载 Infinity Agent 生产部署需要的租户隔离、配额、成本、Secret 租约、评测证据和模型
发布门禁。它不属于 Codex 开源 Agent Loop 的直接翻译，而是把 Codex 已公开的共享 Rollout
预算、可观测性和安全边界扩展到 Java/MySQL 多进程部署。

因此本模块统一标记为 **Infinity 工程适配**，不会把多租户表、Kubernetes 或 Secret Broker
描述成 Codex Core 原生实现。

## 2. 架构位置

```text
HTTP 身份边界
  ↓ TenantContext（仅同步请求）
Agent Thread.tenantRef（后台任务事实来源）
  ↓
ProductionGovernance
  ├── GovernancePolicy
  ├── GovernanceStore
  ├── SecretBroker
  └── GovernanceAudit
       ↓
MySQL / OpenTelemetry / 部署平台
```

后台任务、恢复器和模型用量记录不能依赖线程本地租户；它们必须从持久化 Thread 读取
`TenantRef`。

## 3. 核心流程

### 3.1 任务准入与释放

```text
创建 Task
  ↓
按 tenant 锁定并发与当日用量
  ↓
校验最大并发、Token、成本和任务时长策略
  ↓
创建 Task quota lease
  ↓
正常完成 / 失败 / 中断
  ↓
幂等释放 lease
```

累计 Token 和成本使用稳定事件 ID 幂等记账。任务截止时间由控制面的低频监视器转换为正常
Runtime 中断，不会直接篡改 Task 终态。Token/成本策略在下一次任务准入前阻止继续消费，但一次
已经发出的供应商请求仍可能造成最多一次调用的额度超调；没有可靠 tokenizer 和供应商预授权
协议时，不能把估算值冒充精确硬上限。

当前用量监听采用包含 Task attempt 与 Model attempt 的幂等键，但还没有独立的可恢复 Usage
Outbox。“供应商已返回、治理存储写入前进程强杀”的极端窗口可能漏记一次调用，因此当前能力
适合配额保护和成本观测，尚不能单独作为财务计费账本。

### 3.2 Secret

`TaskScopedSecretBroker` 只保存 resolver 和租约元数据。Secret 值按 Task 临时解析，不写入
数据库、日志、审计、测试报告或源码包。生产环境应由 Vault、KMS 或云 Secret 服务实现
`SecretBroker`，不能把宿主机环境变量当作多租户隔离。

### 3.3 模型发布

```text
固定 Evals 运行
  ↓
写入不可变评测证据
  ↓
ProductionGovernance 校验模型/Prompt 版本、通过率和样本集
  ↓
激活或拒绝
  ↓
故障时回滚到上一个已通过版本
```

## 4. 核心类型

- `ProductionGovernance`：任务准入、用量、发布门禁和审计的应用服务；
- `GovernancePolicy`：租户限制、模型价格和发布要求；
- `GovernanceStore`：跨进程配额、用量、评测和审计端口；
- `InMemoryGovernanceStore`：单进程测试存储；
- `GovernanceAudit`：不含 Prompt、源码和 Secret 的安全审计事实；
- `TenantContext`：同步入口的短生命周期租户上下文；
- `SecretBroker`：Task 级短期 Secret 租约端口；
- `TaskScopedSecretBroker`：不持久化 Secret 值的基础实现。

## 5. 安全与租户不变量

- Thread 创建后固定 `TenantRef`，跨租户读取返回不可枚举结果；
- 任务配额和用量在持久化层按租户原子裁决；
- 用量事件幂等，旧 Runtime 晚到上报不能重复计费；
- Secret 值不能进入日志、数据库、Rollout 或工具结果；
- Header 只可承载上游已认证身份，不能自行证明租户；
- 模型升级必须引用固定 Eval 证据，不能只凭配置开关进入生产；
- OpenTelemetry 只记录低基数字段和数值，不记录 Prompt、工具正文或供应商完整异常。

## 6. Codex 对齐边界

可以从 Codex 公开实现映射的部分：

- 根 Agent 树共享执行/rollout 预算；
- 模型、工具和任务生命周期可观测；
- Secret、权限和执行能力不能由模型文本提升；
- 评测是模型和 Agent 行为变更的必要门禁。

公开 Core 无法证明的部分：

- MySQL 多租户表结构；
- HTTP 租户 Header；
- Kubernetes 拓扑；
- Secret Broker 产品实现；
- 企业计费和模型灰度控制面。

这些均属于 Infinity 的部署适配，而不是 Codex 事实。

## 7. 测试

```text
.\mvnw.cmd -pl production-governance -am test
```

生产验收还需包含 MySQL 并发、身份系统、真实 Secret 服务、OTLP Collector 和 Kubernetes
NetworkPolicy 场景。
