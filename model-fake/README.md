# model-fake

## 1. 模块职责

该模块提供无网络、可重复、可控制的模型实现，用于隔离验收 Agent Runtime。它不用于生产模型调用。

## 2. 核心类

| 类 | 职责 |
|---|---|
| `DeterministicModelGateway` | 固定先请求 `echo` 工具，再根据工具结果返回最终文本，用于最小闭环测试。 |
| `ScriptedModelGateway` | 按测试脚本返回文本、工具调用、异常、阻塞或回调行为，用于并发、中断和恢复 Case。 |

## 3. 使用场景

- 验证 Model → Tool → Observation → Model 闭环；
- 模拟 429、网络异常和不可重试错误；
- 构造阻塞调用测试协作式中断与强制终止；
- 构造多个 Tool Call 测试并行、排他和结果顺序；
- 在不消耗 Token 的情况下运行 CI。

## 4. 约束

测试断言不得依赖随机模型行为。真实 Provider Adapter 上线前，必须先通过本模块驱动的 Runtime 验收集。
