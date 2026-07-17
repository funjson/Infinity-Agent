# 阶段 1 当前实现状态

## 已实现

- [x] Maven 多模块目录与依赖方向
- [x] Java 21 编译基线
- [x] Spring Boot 控制面骨架
- [x] MySQL 8.4 Docker Compose
- [x] Flyway V1 Schema
- [x] Thread / Turn / Item 领域对象
- [x] Thread 多轮生命周期：成功 Turn 后回到 `IDLE`
- [x] ModelGateway SPI
- [x] Tool SPI 与 Tool Registry
- [x] Agent Tool Loop
- [x] Fake Model
- [x] Echo Tool
- [x] 最大步数保护
- [x] 未知 Tool 失败路径
- [x] REST 创建 Thread、提交 Turn、查询 Thread 和 Item
- [x] 单元测试源码
- [x] MySQL Testcontainers 集成测试源码

## 本次已执行验证

- [x] `agent-domain` 主源码使用 `javac --release 21` 编译
- [x] `model-spi` 主源码使用 `javac --release 21` 编译
- [x] `tool-spi` 主源码使用 `javac --release 21` 编译
- [x] `agent-runtime` 主源码使用 `javac --release 21` 编译
- [x] `model-fake` 主源码使用 `javac --release 21` 编译
- [x] 纯模块测试源码通过 JUnit API 编译检查
- [x] MySQL Store 和 Control Plane 主源码通过接口桩编译检查
- [x] 执行确定性 Runtime Smoke Test
- [x] 执行同一 Thread 连续两个 Turn 的 Smoke Test
- [x] 校验所有 POM XML 语法

Smoke Test 实际事件序列：

```text
USER_MESSAGE
TOOL_CALL
TOOL_RESULT
MODEL_TEXT
```

实际结果：

```text
threadStatus = IDLE
turnStatus   = COMPLETED
finalText    = deterministic-complete: <input>
```

## 尚待在具备 Maven Central 和 Docker 的环境执行

- [ ] `./mvnw clean verify`
- [ ] `RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify`
- [ ] `docker compose up -d mysql`
- [ ] 启动 Spring Boot 后执行 REST 验收脚本
- [ ] 应用重启后的 MySQL 持久化验收

阶段 1 只有在以上五项全部通过后才标记为完成。
