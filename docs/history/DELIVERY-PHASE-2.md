# Infinity Agent 阶段 2 代码交付说明

交付日期：2026-07-17

## 包含内容

- Java 21 Maven 多模块源码；
- Agent Domain、Model SPI、Tool SPI；
- Submission Loop、Scheduler、Harness、Turn Loop；
- Tool 并行/排他执行和 Durable Tool Ledger；
- 中断、远程取消、任务 Lease 和恢复；
- MySQL V1/V2 Flyway Migration；
- Spring Boot Control Plane 骨架；
- Fake/Scripted Model；
- 单元测试、MySQL 集成测试源码；
- 25 项离线 Runtime 验收；
- Codex 对齐分析和阶段路线图。

## 未包含内容

- `.build*` 本地编译缓存；
- `target` 目录；
- IDE 元数据；
- API Key、Token、`.env` 或凭证文件；
- Maven 本地仓库；
- Docker 镜像。

## 验证命令

```bash
./scripts/verify-phase2.sh
```

完整外部依赖验收：

```bash
./mvnw clean verify
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify
```
