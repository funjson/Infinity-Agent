# Infinity Agent V3 交付清单

## 1. 版本

```text
Project：Infinity Agent（无限 Agent）
Version：0.3.0-SNAPSHOT
Java：21
Spring Boot：4.1.0
Database：MySQL 8.4
Logging：InfinityLogger + SLF4J + Logback
JSON：Jackson 3
```

## 2. 交付模块

```text
infinity-common-logging/
agent-domain/
model-spi/
tool-spi/
agent-runtime/
model-fake/
store-mysql/
control-plane/
docs/
scripts/
docker-compose.yml
pom.xml
mvnw
mvnw.cmd
```

所有 Maven 模块根目录均包含中文 `README.md`。

## 3. V3 主要变更

- 修复 Spring Boot 4 下 Jackson 3 `JsonMapper` 的包路径和注入方式；
- 增加自封装日志模块和 Logback MDC；
- Runtime 由平铺包重构为 12 个职责包；
- 领域、模型 SPI、工具 SPI、MySQL Store 和控制面同步分包；
- 补齐所有命名类型、显式构造器、方法、枚举值和核心分支的中文说明；
- 强化 Submission、Scheduler、Harness、Tool 和 Recovery 设计说明；
- 增加 V3 源码策略门禁、JDK 语法树注释门禁、主源码与测试源码离线全量编译以及模块文档门禁；
- 保持 25 项 Runtime/Harness 行为验收全部通过。

## 4. 建议验收顺序

```bash
# 1. 无网络、无 Docker 的 V3 门禁
./scripts/verify-v3.sh

# 2. Maven 全量测试
./mvnw clean verify

# 3. MySQL 集成测试
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify

# 4. 启动应用
docker compose up -d mysql
./mvnw -pl control-plane -am spring-boot:run
```

## 5. 本次实际验证结果

```text
V3 SOURCE POLICY PASSED
V3 JAVA COMMENT AUDIT PASSED
V3 RUNTIME 验收通过：25 个用例
V3 MAIN SOURCE OFFLINE COMPILE PASSED
V3 TEST SOURCE OFFLINE COMPILE PASSED
V3 OFFLINE GATE PASSED
```

离线门禁还编译了全部 JUnit、MockMvc、Flyway 和 Testcontainers 测试源码，用于发现分包迁移后的测试 import 或方法签名错误，但没有执行这些测试。

交付环境尝试启动 Maven Wrapper 时，因无法解析 `dlcdn.apache.org` 而未能下载 Maven 3.9.16；同时该环境未安装 Docker。因此，本次没有把离线编译结果表述为真实 Spring Boot 启动、MySQL 或 Testcontainers 验收。接收方仍需执行第 4 节中的真实依赖链命令。

完整离线输出见 `docs/V3-VERIFICATION-RESULT.txt`，环境限制见：

- `docs/V3-MAVEN-ENVIRONMENT.txt`；
- `docs/V3-DOCKER-ENVIRONMENT.txt`。

## 6. 不包含内容

交付包不包含：

- `.git`；
- `.build` 和 `target`；
- IDE 元数据；
- MySQL 数据卷；
- API Key、Token 或其他 Secret；
- 真实模型 Adapter；
- Docker Sandbox Worker。

真实模型多协议 Adapter 属于下一阶段。
