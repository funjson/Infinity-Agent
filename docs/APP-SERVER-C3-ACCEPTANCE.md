# Windows 客户端 C3 验收标准

## 1. 阶段目标

C3 只解决客户端可功能测试、可观察和消息事实一致性，不提前实现 Diff、终端、Worktree、
文件浏览或 Subagent 工作台。

对齐的 Codex 公开语义：

- `model/list`；
- `Thread / Turn / Item`；
- `item/agentMessage/delta`；
- `item/completed` 与 Turn 终态裁决；
- Steer、Interrupt 与服务端 Approval 请求。

Electron、React Reducer、MySQL 游标、Electron 文件日志和诊断 IPC 是
**Infinity 工程适配**，不描述为 Codex 原生实现。

## 2. 必须保持的不变量

1. delta 不是恢复事实，最终正文只来自持久化 `MODEL_TEXT`。
2. 流式投影身份必须包含 Thread、Turn、Task、Step、模型 Attempt、输出索引和内容索引。
3. 更高 Attempt 出现后，旧 Attempt 立即失效；旧 Attempt 的晚到事件不能恢复。
   Step 或 Turn 终态到达后，同一 Attempt 的晚到事件同样不能重新创建临时正文。
4. 单分区重复或倒序 sequence 不追加；序号缺口不由客户端猜测补齐。
5. `MODEL_RETRY`、`ERROR`、`TURN_INTERRUPTED` 和失败终态清理相应临时投影。
6. 模型目录只返回已启用且登记的模型，不返回基础指令、端点、凭证或内部指纹。
7. Renderer 不能指定日志路径，也不能获得 Node、Shell、任意 IPC 或供应商凭证。
8. stdout 只承载 JSONL；Java 和 Electron 日志均为 UTF-8、有界、可删除的非事实诊断。
9. 关闭窗口后必须释放 JVM、写线程、请求超时器、订阅、日志写链和 IPC 监听器。

## 3. 自动化测试矩阵

| ID | 场景 | 自动化位置 | 预期结果 |
|---|---|---|---|
| C3-01 | 三次失败流、第四次成功 | `conversation-state.test.ts` | 页面只保留第四次投影，最终只保留一个 `MODEL_TEXT`。 |
| C3-02 | 重试耗尽 | `conversation-state.test.ts` | 临时正文清空，只展示失败状态。 |
| C3-03 | 重复、倒序和旧 Attempt 晚到 | `conversation-state.test.ts` | 不重复追加，不恢复旧尝试。 |
| C3-04 | Thread 切换与页面重建 | `conversation-state.test.ts` | 旧 Thread 流式投影清空。 |
| C3-05 | 中文与输出分区 | `conversation-state.test.ts` | `你好，世界`、`outputIndex`、`contentIndex` 保持不变。 |
| C3-06 | 模型目录稳定排序 | `StaticModelInfoCatalogTest`、`RoutingModelGatewayTest` | 按 `providerId/modelId` 排序。 |
| C3-07 | `model/list` 协议与脱敏 | `AppServerConnectionTest`、`ControlPlaneAppServerBackendTest` | 仅返回安全字段，`nextCursor=null`。 |
| C3-08 | 协议版本与新通知名 | `AppServerConnectionTest` | 只接受版本 2，发送 `item/agentMessage/delta`。 |
| C3-09 | 中文 JSONL 往返 | `AppServerConnectionTest` | 中文客户端名、服务端版本与目录无乱码。 |
| C3-10 | Electron 日志脱敏 | `desktop-log-store.test.ts` | 中文保留，常见密钥和物理换行被清理；诊断面板拒绝第三方任意 stderr。 |
| C3-11 | Electron 日志轮转 | `desktop-log-store.test.ts` | 当前文件到 8 MB 后轮转，不持有常驻句柄。 |
| C3-12 | 真实 Electron 窗口 | `client-c3.spec.ts` | 完成真实 JVM 握手、模型目录与诊断面板交互。 |
| C3-13 | DeepSeek/GLM 冒烟 | `RealProviderSmokeTest` | 显式开关后各执行一次无工具单轮请求。 |

## 4. 正式验收命令

Java 工程门禁：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
```

客户端门禁：

```powershell
cd client-windows
npm.cmd ci
npm.cmd run verify
```

默认 `npm run verify` 会运行 Vitest、TypeScript/Vite 生产构建，并发现 Playwright Electron
用例；未设置 `RUN_ELECTRON_E2E=true` 时，真实窗口用例明确标记为跳过。

真实窗口测试需要先准备 Docker MySQL、构建后的 Control Plane Jar、至少一个已启用模型目录，
然后执行：

```powershell
$env:RUN_ELECTRON_E2E='true'
npm.cmd run test:e2e
```

真实供应商冒烟默认关闭。显式配置模型和凭证后执行：

```powershell
$env:RUN_REAL_MODEL_TESTS='true'
.\mvnw.cmd -B -ntp -f model-openai\pom.xml -Dtest=RealProviderSmokeTest test
```

凭证只从环境变量读取，不得进入日志、报告或源码。

## 5. 当前验收记录

本次实现已经执行：

- Vitest：3 个测试文件、12 个用例通过；
- TypeScript 主进程与 Renderer 编译、Vite 生产构建通过；
- Playwright 已发现 1 个真实 Electron 用例；因未设置真实环境开关，明确跳过；
- App Server：7 个 JUnit 用例通过；
- Model 路由目录：3 个 JUnit 用例通过；
- Control Plane 相关：7 个 JUnit 用例通过；
- DeepSeek/GLM 冒烟测试类完成真实依赖编译，2 个用例因未开启网络开关而明确跳过；
- `npm audit --omit=dev`：生产依赖 0 个已知漏洞；
- Java 中文 Javadoc 审计与 `git diff --check` 通过；
- 全 Reactor 主源码使用真实 Maven 依赖完成编译和安装。

尚未宣称通过：

- `RUN_ELECTRON_E2E=true` 的真实 Electron + MySQL 场景；
- `RUN_REAL_MODEL_TESTS=true` 的 DeepSeek/GLM 网络冒烟；
- 当前 Windows 主机未安装 Python 3，`check-source-policy.py` 与完整
  `verify-s4.ps1` 尚未在本机执行；
- 全 Reactor `clean verify`。

全 Reactor 当前还会遇到既有 `agent-collaboration` 测试失败与部分无测试模块的
`failIfNoTests` 门禁冲突。这些不是 C3 功能通过的替代项，修复前不能把精确模块测试表述成
全工程验收通过。
