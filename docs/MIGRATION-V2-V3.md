# Infinity Agent V2 到 V3 迁移说明

## 1. Maven 坐标

项目版本由：

```text
0.2.0-SNAPSHOT
```

升级为：

```text
0.3.0-SNAPSHOT
```

新增模块：

```text
infinity-common-logging
```

## 2. Jackson 迁移

V2 中错误或过时的引用：

```java
com.fasterxml.jackson.databind.ObjectMapper
```

V3 使用 Spring Boot 4 默认 Jackson 3：

```java
tools.jackson.databind.json.JsonMapper
tools.jackson.databind.JsonNode
tools.jackson.core.JacksonException
```

自定义 Bean 若需要 JSON 映射器，应直接注入 `JsonMapper`。

## 3. 包路径迁移

### agent-domain

```text
dev.infinityagent.domain.*
```

迁移到：

```text
dev.infinityagent.domain.thread.*
dev.infinityagent.domain.turn.*
dev.infinityagent.domain.task.*
dev.infinityagent.domain.tool.*
dev.infinityagent.domain.transcript.*
dev.infinityagent.domain.model.*
dev.infinityagent.domain.cancellation.*
```

### agent-runtime

原平铺路径：

```text
dev.infinityagent.runtime.*
```

迁移到：

```text
dev.infinityagent.runtime.api.*
dev.infinityagent.runtime.harness.*
dev.infinityagent.runtime.scheduler.*
dev.infinityagent.runtime.submission.*
dev.infinityagent.runtime.step.*
dev.infinityagent.runtime.tool.*
dev.infinityagent.runtime.recovery.*
dev.infinityagent.runtime.store.*
dev.infinityagent.runtime.model.*
dev.infinityagent.runtime.cancellation.*
dev.infinityagent.runtime.config.*
dev.infinityagent.runtime.event.*
dev.infinityagent.runtime.exception.*
dev.infinityagent.runtime.support.*
```

其他模块的完整新路径可通过各模块 README 查询。

## 4. 日志迁移

V2 的直接日志调用迁移为：

```java
private static final InfinityLogger LOGGER =
        InfinityLogger.getLogger(CurrentClass.class);
```

任务级日志：

```java
LOGGER.info(event, threadId, turnId, taskId, safeDetail);
```

步骤或工具级日志：

```java
LOGGER.info(
        event,
        AgentLogContext.task(threadId, turnId, taskId)
                .withStep(stepId)
                .withToolCall(callId),
        safeDetail
);
```

业务代码不得直接使用 `LoggerFactory`。此外，V3 要求所有命名类型、显式构造器和方法具有具体的中文 Javadoc，迁移旧扩展代码时需要一并补齐。

## 5. 行为兼容性

以下行为保持兼容：

- Thread 单活动任务；
- START / STEER / INTERRUPT；
- Task Lease 和 Heartbeat；
- Tool 并行/排他栅栏；
- Tool Result 原始顺序；
- Dispatch Boundary；
- UNKNOWN 与非幂等对账；
- Workspace 和 Tool Catalog 漂移检测；
- 协作式取消和强制终止；
- 过期 Lease 恢复。

V2 使用旧包路径的调用方需要更新 import。
