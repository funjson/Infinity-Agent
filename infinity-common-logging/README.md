# infinity-common-logging

## 1. 模块职责

该模块提供 Infinity Agent 统一日志门面。业务模块只依赖 `InfinityLogger`，日志实际输出由控制面的 Logback 完成。

它主要解决三个问题：

1. 统一 Agent 会话、轮次、任务、步骤和工具调用的 MDC 关联字段；
2. 禁止业务代码直接拼接可能包含提示词、源码、工具参数或凭证的日志；
3. 在线程池和虚拟线程场景下，确保 MDC 在作用域结束后被正确恢复。

## 2. 架构位置

```text
agent-runtime / store-mysql / control-plane
                    │
                    ▼
            InfinityLogger
                    │
                    ▼
              SLF4J API
                    │
                    ▼
      Logback（由 control-plane 提供）
```

本模块只依赖 `slf4j-api`，不绑定具体日志后端。可运行应用通过 Spring Boot Starter 和 `logback-spring.xml` 使用 Logback。

## 3. 包结构

```text
dev.infinityagent.logging
├── AgentLogContext
├── InfinityLogger
└── InfinityMdcScope
```

## 4. 核心类说明

| 类 | 职责 |
|---|---|
| `AgentLogContext` | 保存 `traceId`、`agentThreadId`、`turnId`、`taskId`、`stepId` 和 `toolCallId`，并提供不可变的上下文补充方法。 |
| `InfinityLogger` | 封装 DEBUG、INFO、WARN、ERROR 日志；清理换行、限制详情长度，并禁止记录第三方异常正文。 |
| `InfinityMdcScope` | 使用 try-with-resources 临时写入 MDC，并在结束时恢复进入作用域前的值。该类仅供日志模块内部使用。 |

## 5. 使用方式

```java
private static final InfinityLogger LOGGER =
        InfinityLogger.getLogger(AgentHarness.class);

LOGGER.info(
        "infinity.agent.task.started",
        AgentLogContext.task(threadId, turnId, taskId).withStep(stepId),
        "attempt=" + attempt
);
```

## 6. 日志约束

允许记录：标识、状态、计数、哈希、耗时、异常类型。

禁止记录：用户提示词、源码正文、工具原始参数、工具原始输出、API Key、Token、Secret 和供应商原始错误响应。

业务模块不得直接使用 `LoggerFactory`、`System.out`、`System.err` 或 `printStackTrace()`。

模型流式观察失败使用 `infinity.agent.model.stream_observer_failed`。该事件只允许包含
Thread/Turn/Task/Step 关联标识、流事件类型、模型重试 attempt 和异常类型；禁止记录文本 delta、
工具参数 delta、Provider State 或异常消息。观察器属于 UI/诊断旁路，它的异常必须被 Runtime
隔离，不能触发模型重试，也不能改变采样或任务终态。

底层 SDK 流关闭失败使用 `infinity.agent.model.stream_close_failed`。该事件只允许记录关联标识、
协议名和异常类型；资源回收异常不能反向覆盖已经形成的 sampling 终态，也不得展开供应商响应。

## 7. 构建与测试

模块使用 JUnit 和测试作用域的 Logback 验证以下行为：

- Agent 关联字段进入单条日志事件的 MDC；
- 日志调用结束后恢复进入作用域前的 MDC，避免线程复用串线；
- 详情中的换行、回车和制表符被清理，超长详情被截断；
- 异常日志只记录异常类型，不记录可能包含提示词、源码或凭证的异常正文。

测试依赖中的 Logback 只用于验证 SLF4J 门面；生产后端仍由可运行应用负责装配。

```bash
./mvnw -B -ntp -pl infinity-common-logging -am verify
```
