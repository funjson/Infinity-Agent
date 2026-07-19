# Infinity Agent V3 变更记录

> 历史归档：本文记录 V3 当时的工程变化。V3 曾加入的伪依赖编译方式已在 S4.1 删除，不能作为当前验收依据。

## 版本升级

```text
V2：0.2.0-SNAPSHOT
V3：0.3.0-SNAPSHOT
```

## 修复

### Spring Boot 4 / Jackson 3

- 删除 `com.fasterxml.jackson.databind.ObjectMapper` 依赖方式；
- `AgentRuntimeConfiguration` 改为注入 `tools.jackson.databind.json.JsonMapper`；
- `EchoTool` 使用 `tools.jackson.databind.JsonNode`；
- JSON 解析异常使用 `tools.jackson.core.JacksonException`；
- 增加源码门禁，禁止主代码重新引入 `com.fasterxml.jackson`。

### MySQL Store 编译问题

- 修复任务租约 CAS 失败日志引用局部事务变量、导致主源码无法编译的问题；
- 当时增加过 Store 与控制面签名检查；该伪依赖编译方式已由真实 Maven Reactor 取代。

## 工程结构

### 新增模块

- `infinity-common-logging`：统一日志门面和 MDC。

### Runtime 分包

```text
api / cancellation / config / event / exception / harness /
model / recovery / scheduler / step / store / submission / support / tool
```

### 其他模块分包

- `agent-domain`：按 cancellation、model、task、thread、tool、transcript、turn 划分；
- `model-spi`：按 exception、message、output、protocol、request 划分；
- `tool-spi`：按 definition、execution、exception 划分；
- `store-mysql`：按 config、repository 划分；
- `control-plane`：按 api、application、bootstrap、config、tool 划分。

## 日志

- 新增 `AgentLogContext`；
- 新增 `InfinityLogger`；
- 新增 MDC 安全作用域；
- 新增 `logback-spring.xml`；
- Runtime 日志关联到 Thread、Turn、Task、Step 和 Tool Call；
- ERROR 日志仅记录异常类型，不记录第三方异常正文。

## 注释和文档

- 所有命名类型、显式构造器和方法使用中文 Javadoc；
- 所有枚举值补充中文语义；
- 核心私有方法说明状态变化、并发约束、异常和设计原因；
- 删除可复制到任意类型或方法上的模板化注释；
- 新增基于 JDK 语法树的 `check-java-comments.sh`，避免仅靠正则漏检嵌套类型和私有方法；
- Harness、调度、工具派发、中断和恢复的关键分支增加中文原因说明；
- 每个 Maven 模块新增中文 README 和完整类清单；
- 新增编码规范、迁移说明和 V3 验收文档；
- 当时增加过测试源码签名检查；S4.1 已删除该实现并改由真实 JUnit、Mockito、MockMvc、Flyway 与 Testcontainers 依赖编译和运行。

## Runtime 行为

V3 不改变 V2 已验证的核心语义。25 项确定性 Runtime/Harness Case 全部保持通过。

另外，中断模型可见标记改为中文，但语义保持不变：恢复后的模型不得假设中断时仍在执行的工具已经成功。
