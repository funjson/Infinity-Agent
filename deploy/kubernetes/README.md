# Kubernetes 部署模板

## 1. 定位

该目录提供阶段 12 的最小生产部署模板，是 **Infinity 工程适配**，不是 Codex 开源 Core 的
部署拓扑。模板只表达安全边界，不包含可直接用于任意环境的完整云平台方案。

## 2. 文件

- `control-plane.yaml`：无特权、只读根文件系统的控制面 Deployment；
- `worker.yaml`：独立 Worker Deployment，不挂载 Docker Socket；
- `network-policy.yaml`：默认拒绝并按显式目的开放必要流量的基线。

## 3. 部署前必须替换

- 把 `example.invalid/...@sha256:000...` 替换为经过签名验证的不可变镜像摘要；
- 创建环境专用 ConfigMap 和 Secret 引用，禁止把 Secret 值写进 YAML；
- 按实际 MySQL、模型供应商、OTLP Collector 和 MCP 地址补充最小 egress；
- 配置独立 ServiceAccount、RBAC、Pod Security、资源配额和节点隔离；
- Worker 需要的 Workspace 卷必须按任务隔离，不能多个 Agent 共享可写目录；
- 如使用容器编排创建一次性 Sandbox，应由受限 Worker 控制面完成，不能挂载宿主
  Docker Socket。

## 4. 当前边界

模板不包含云厂商 IAM、Secret Store CSI、Service Mesh、镜像签名验证器和自动扩缩容策略。
这些依赖目标平台，必须在真实部署设计中补齐并经过威胁建模。
