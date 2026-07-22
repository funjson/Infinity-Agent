# S4.2 Codex 流式模型语义映射

## 1. 文档目的

本阶段不是为 Infinity 自行增加一套“看起来像流式”的回调，而是把 Codex 已公开的模型
事件、工具派发、sampling 终止和取消语义映射到 Java Runtime。参考源码固定到 Codex
提交 `4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a`，避免后续主分支变化让设计依据漂移。

## 2. Codex 参考语义

### 2.1 瞬时事件与权威完成项

Codex 的 Responses SSE 适配会把文本 delta、推理 delta 等转换为增量事件；
`response.output_item.done` 则携带完整 `ResponseItem`，属于权威完成边界：

- [Responses SSE 归一化](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/codex-api/src/sse/responses.rs#L327)
- [OutputItemDone 的持久化和工具 Future](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/core/src/stream_events_utils.rs#L188)

因此，工具参数 delta 不能直接形成工具执行事实；只有完整 Function Call Item 才能进入
工具分发。

### 2.2 sampling 完成不等于 Turn 完成

`response.completed` 结束的是当前一次模型 sampling。Codex 仍会等待本轮已经创建的工具
Future，并依据工具结果和 `needs_follow_up` 决定是否继续下一次 sampling：

- [Turn 处理 OutputItemDone](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/core/src/session/turn.rs#L2060)
- [Completed 作为 sampling 终态](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/core/src/session/turn.rs#L2288)
- [sampling 后等待工具结果](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/core/src/session/turn.rs#L2483)

这也是“模型已经结束响应”不能被解释为“任务已经完成”的直接依据。

### 2.3 异常结束与取消

Codex 不把 `failed`、`incomplete` 或缺少正常终态的物理 EOF 当作成功。取消会包围流的
创建与逐事件读取，释放流时继续向底层连接传播取消；已经启动的工具仍需完成收口：

- [Responses 终态与流关闭](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/codex-api/src/sse/responses.rs#L492)
- [ResponseStream 释放](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/core/src/client_common.rs#L104)
- [流创建和 next 的取消边界](https://github.com/openai/codex/blob/4f3852107e5eedeb4cb89b57a6d4a35b49f8a59a/codex-rs/core/src/session/turn.rs#L1983)

## 3. Infinity 类型映射

| Codex 语义 | Infinity 类型 | 说明 |
|---|---|---|
| 文本 delta | `ModelTextDelta` | 只用于 UI/SSE 观察，不写 Transcript |
| Function 参数 delta | `ModelToolArgumentsDelta` | 必须先确定 Call ID 与工具名，不可执行 |
| `OutputItemDone` | `ModelOutputItemCompleted` | 权威完整输出项，不交给可失败降级的观察器 |
| `response.completed` | `ModelResponseCompleted` | 只结束一次 sampling，允许 `FINAL/TOOL_CALLS` |
| `failed/incomplete` | `ModelResponseTerminated` | Infinity 跨协议统一终态，只保留安全非工具项 |
| 流读取 | `ModelResponseStream#next` | Runtime 主动拉取并裁决事件顺序和归属 |
| SDK 异步边界 | `AsyncSdkEventCursor` | 有界队列把异步回调局部转换成可取消 pull 游标 |
| Stream Drop/Cancel | `CancellationSignal#onCancellation` | 连接建立和读取期间均可主动关闭 SDK `AsyncStreamResponse` |
| 增量消费者 | `ModelStreamObserver` | 观察器异常被隔离，不能触发供应商重试 |

`ModelGateway#generate` 继续作为同步供应商或 Fake Model 的最小实现。默认
`openStream` 使用 `ModelResponseStream#fromStep` 合成相同的完成项和终态，因此 Runtime
只维护一种消费路径。

## 4. 两种线协议的差异

### 4.1 Responses API

`ResponsesStreamAssembler` 使用 SDK `ResponseAccumulator` 保留最终 Response；供应商事件由
`AsyncSdkEventCursor` 有界排队，Runtime 变慢时不会无限堆积。同时：

1. 文本和 Function Arguments delta 形成瞬时事件；
2. `output_item.added/done` 建立 Function Call 的稳定身份；
3. `output_item.done` 立即形成 `ModelOutputItemCompleted`；
4. `completed/failed/incomplete` 形成 sampling 终态；
5. 最终 Response 与已完成 Item 交叉校验；
6. 终态之前的 EOF 按可重试传输失败处理。

### 4.2 Chat Completions

Chat 兼容协议没有 `output_item.done`。`ChatCompletionStreamAssembler` 因而必须：

1. 按 `tool_call.index` 隔离多个工具参数流；
2. 独立拼接 SDK 不会保留的 `reasoning_content` 扩展；
3. 收到 `finish_reason` 后拒绝新的业务 delta；
4. 继续读取到物理 EOF，以接收可能晚到的 Usage-only Chunk；
5. 使用 SDK accumulator 组装完整 ChatCompletion；
6. 最后按规范顺序合成 `ModelOutputItemCompleted` 和 sampling 终态。

该行为是 **Infinity 多供应商工程适配**，不描述为 Codex 原生 Chat 流程。

## 5. 当前有意保留的差异

Codex 能在 `OutputItemDone` 后持久化完整 Item 并启动工具 Future，随后继续读取剩余模型
事件。Infinity 当前虽然识别同等语义的 `ModelOutputItemCompleted`，但
`ModelInvocationRuntime` 会先聚合本次 sampling 的完成项；只有收到明确终态后，
`RegularSessionTask` 才在一个 `ModelOutputBatch` 中原子写入 Transcript/Item，并派发工具。

选择这一差异的原因是：

- Chat 兼容协议没有逐 Item 完成边界；
- MySQL 是跨 JVM 事实来源，工具派发前需要稳定恢复点；
- 非正常终态必须丢弃本响应的工具调用，但仍可保留已完成文本和 Provider State；
- 当前 Tool Ledger 的恢复契约以完整批次为派发边界。

代价是 Responses 工具启动延迟高于 Codex。若未来要提前派发，必须先设计逐 Item 事务、
sampling 失败后的工具补偿、晚到结果和跨进程恢复，不能只把调用位置向前移动。

## 6. 核心不变量

1. delta 永远不能直接执行工具或写入权威 Transcript；
2. 事件必须属于当前 Thread、Turn、Task、Step 和 model attempt；
3. 同一 model attempt 的事件序号严格递增；
4. 输出序号和供应商 Item ID 在一次 sampling 内不得重复；
5. 正常终态与是否存在工具调用必须一致；
6. 非正常终态不允许任何工具调用跨过派发边界；
7. 物理 EOF 不等于协议完成；
8. 观察器失败不改变模型结果，也不触发模型重试；
9. 取消必须能够关闭阻塞读取，且资源关闭回调必须幂等；
10. 完成项按供应商全局顺序进入后续 Transcript 批次。
