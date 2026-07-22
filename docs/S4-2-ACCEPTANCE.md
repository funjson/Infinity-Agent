# S4.2 真实流式模型协议验收标准

## 1. 阶段目标

本阶段验证 Responses 与 Chat Completions 的真实流式数据能够归一为同一个 Runtime 事件
契约，并且不会因增量、断流、观察器异常或取消而产生半截工具调用、重复模型请求或错误
任务终态。

## 2. 验收不变量

- 正常 sampling 的完整输出只来自 `ModelOutputItemCompleted`；非正常终态只能采用
  `ModelResponseTerminated` 明确授权保留的安全非工具输出；
- `ModelResponseCompleted/Terminated` 之前的 EOF 必须失败；
- delta 只进入 `ModelStreamObserver`，不直接写 Transcript；
- 多工具参数按稳定索引隔离，不能互相串接；
- 正常终态与工具调用存在性一致；
- 非正常终态只保留安全非工具项；
- 观察器异常不触发模型重试；
- 取消主动关闭底层流；
- SDK 异步回调通过有界队列进入 pull Runtime，不允许无限缓存 delta；
- 同步与流式网关的最终 `ModelStep` 语义一致；
- `streaming` 配置参与无凭证路由指纹，旧 Task 不静默切换传输模式。

## 3. 测试矩阵

| ID | 场景 | 预期结果 |
|---|---|---|
| S4.2-01 | Responses 文本 delta | 按 output/content index 发布瞬时事件 |
| S4.2-02 | Responses Function Arguments delta | 身份完成后按原顺序发布 |
| S4.2-03 | Responses 多工具交错增量 | 按 output index 隔离，不串参数 |
| S4.2-04 | Responses output_item.done | 形成权威完成项并保持全局顺序 |
| S4.2-05 | Responses completed | 形成正常 sampling 终态 |
| S4.2-06 | Responses failed/incomplete | 不派发工具，只保留安全非工具项 |
| S4.2-07 | Responses 终态前 EOF | 分类为可重试传输失败 |
| S4.2-08 | Chat 文本和工具 delta | 按 tool index 隔离并发布观察事件 |
| S4.2-09 | Chat reasoning_content 多 Chunk | 独立拼接并形成 Provider State |
| S4.2-10 | Chat finish 后仍有业务 delta | 协议失败，不返回完整响应 |
| S4.2-11 | Chat Usage-only Chunk | 完整消费并保留最终 Usage |
| S4.2-12 | Chat 无 finish reason 即 EOF | 分类为可重试传输失败 |
| S4.2-13 | Runtime 观察器抛异常 | 采样继续，供应商只调用一次 |
| S4.2-14 | Runtime 事件上下文或序号错误 | 以不可重试契约错误终止 |
| S4.2-15 | 正常终态与工具调用矛盾 | 不进入 Harness |
| S4.2-16 | 同步网关 fallback | 合成完成项和终态，结果等价 |
| S4.2-17 | 取消阻塞流 | 关闭 SDK StreamResponse 并传播取消 |
| S4.2-18 | 回调注册/解除/取消竞争 | 已注册动作只触发一次，异常互相隔离 |
| S4.2-19 | 模型输出全局顺序 | 文本、工具、Provider State 顺序不被分类重排 |
| S4.2-20 | streaming 配置漂移 | 路由指纹变化，旧 Task 恢复被阻断 |

## 4. 对应测试源码

- `agent-runtime/.../CancellationTokenSourceTest`：取消回调与资源释放；
- `agent-runtime/.../ModelInvocationRuntimeFencingTest`：EOF、观察器和非正常终态；
- `agent-runtime/.../RuntimeAcceptanceMain`：Harness 输出顺序、工具派发和终止收口；
- `model-openai/.../OpenAiGatewayWireTest`：正式 SDK 的本机回环线协议；
- `model-openai/.../OpenAiProviderConfigTest`：流式配置路由指纹。

## 5. 本轮执行状态

本轮在用户要求下不执行完整测试。主源码与测试源码已使用 Maven 单线程 `test-compile`
验证；新增和调整的 JUnit 用例只作为待用户执行的验收资产，不能把“测试源码可编译”
描述成“测试通过”。

正式验收仍使用：

```text
Windows：powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
Linux/macOS：bash scripts/verify-s4.sh
```

MySQL、Docker 和真实供应商测试继续按独立开关报告，不能与默认 Surefire 结果混在一起。
