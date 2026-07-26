# App Server C2 验收标准

## 1. 代码验收

- `app-server` 是独立 Maven 模块，协议不依赖 Spring Boot、MySQL 或 Electron；
- `client-windows` 的 Main、Preload、Shared 和 Renderer 代码全部位于客户端模块；
- 新增类型、方法、状态、异常和资源关闭分支具有中文说明；
- 后端业务日志只通过 `InfinityLogger`，stdout 只承载 JSONL；
- 每个新增模块 README 能说明核心类型、流程、限制和测试命令；
- 没有使用无限队列、公共线程池或无上限 UI 列表。

## 2. App Server 用例

| ID | 场景 | 预期 |
|---|---|---|
| C1-01 | 初始化前调用业务方法 | 返回稳定未初始化错误。 |
| C1-02 | initialize 后未发送 initialized | 仍拒绝业务方法。 |
| C1-03 | Thread 新建、列表和读取 | 返回同一持久化事实。 |
| C1-04 | Turn START | 立即返回提交回执，Runtime 后台运行。 |
| C1-05 | 活动 Turn STEER | 使用 expectedTurnId 投递同一 Submission Loop。 |
| C1-06 | 旧 Turn STEER | fence 失败，不改变当前 Turn。 |
| C1-07 | 活动 Turn INTERRUPT | 进入 Runtime 协作取消与强制终止流程。 |
| C1-08 | Item 订阅 | 按 sequence 单调发布，重复唤醒不改变事实。 |
| C1-09 | 断线重连 | `thread/read` 与订阅游标恢复最近事实。 |
| C1-10 | 模型 delta 堵塞 | delta 可丢弃，最终 Item 仍能恢复正文。 |
| C1-11 | 审批请求 | 服务端请求 ID 与原审批、Task attempt 正确关联。 |
| C1-12 | 审批期间断开 | 不自动批准或拒绝，重连后可重新呈现。 |
| C1-13 | 超长输入行 | 有界拒绝，后续完整行仍可读取。 |
| C1-14 | 慢 stdout | 队列有界，不产生无限内存增长。 |
| C1-15 | EOF/shutdown | 写线程、订阅、审批关联和 Spring 资源全部释放。 |

## 3. Windows 客户端用例

| ID | 场景 | 预期 |
|---|---|---|
| C2-01 | 重复启动应用 | 第二实例只聚焦首个窗口，不创建第二 JVM。 |
| C2-02 | 后端 Jar 缺失 | 页面显示失败状态，不循环拉起子进程。 |
| C2-02A | 生产包缺少内置 JRE | 启动失败，不回退扫描系统 Java。 |
| C2-03 | Java 启动/握手 | 只在 initialized 完成后进入 ready。 |
| C2-04 | 切换 Thread | 先解除旧订阅，再读取和订阅新 Thread。 |
| C2-05 | Renderer 重载 | 监听器不累积，历史从 App Server 重建。 |
| C2-06 | 长 Thread | 内存最多 2,000 个 Item，DOM 最多 500 个。 |
| C2-07 | START/STEER | UI 根据活动 Turn 选择明确操作，不猜测用户意图。 |
| C2-08 | Interrupt | 请求携带页面最后观察到的 Turn ID。 |
| C2-09 | Approval | 批准、拒绝和取消都回到同一服务端请求 ID。 |
| C2-10 | 后端崩溃 | 全部 pending Promise 失败并清理，状态变为 failed。 |
| C2-11 | 正常退出 | 先 shutdown，Java 进程在宽限期内退出。 |
| C2-12 | Java 不响应退出 | 只终止本客户端创建的 PID 树。 |
| C2-13 | 非法或超长 stdout | 协议失败关闭连接，不继续解释不可信数据。 |
| C2-14 | IPC 越权 | Renderer 不能调用白名单外 App Server 方法。 |
| C2-15 | 导航与新窗口 | 任意导航被拒绝，HTTPS 链接只交给系统浏览器。 |

## 4. 真实门禁

```powershell
.\mvnw.cmd -pl app-server,control-plane -am test

Set-Location client-windows
npm.cmd test
npm.cmd run build
```

完整仓库门禁仍为：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
```

MySQL、真实模型和 Windows 安装包场景是否执行必须单独报告。源码扫描、TypeScript 编译或
Mock 后端测试不能替代这些真实基础设施验收。
