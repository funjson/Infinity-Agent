# Infinity Agent 阶段 2 交付清单

## 版本

```text
Project: Infinity Agent（无限 Agent）
Version: 0.2.0-SNAPSHOT
Java: 21
Spring Boot: 4.1.0
Database: MySQL 8.4
```

## 交付内容

```text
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

不包含 `.build`、IDE 元数据、数据库数据卷或任何 Secret。

## 建议验收顺序

```bash
# 1. 无外部依赖的 Runtime/Harness 门禁
./scripts/verify-phase2.sh

# 2. Maven 全量测试
./mvnw clean verify

# 3. MySQL 集成测试
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify

# 4. 启动 MySQL 与控制面
docker compose up -d mysql
./mvnw -pl control-plane -am spring-boot:run
```

## 已在交付环境执行

```text
SOURCE POLICY PASSED
PHASE-2 ACCEPTANCE PASSED: 25 cases
```

## 未在交付环境执行

由于交付运行环境不保证 Maven Central 与 Docker/MySQL 可用，以下结果需在接收方开发环境确认：

```text
Maven 全量依赖构建
Testcontainers MySQL 集成测试
Spring Boot + MySQL REST 端到端测试
```
