# Infinity Agent V3 历史验收范围

> 本文档是 V3 能力范围的历史索引。旧版编译桩已删除，当前验收必须使用真实 Maven 依赖和 JUnit 生命周期。

## 1. V3 目标

V3 将 Runtime 验证代码整理为 Spring Boot 4 / Java 21 多模块工程，并保持以下 Codex 风格语义可解释：

- Thread 内提交串行化；
- SessionTask 生命周期；
- Model → Tool → Observation 循环；
- Steer 与中断；
- 并行安全工具和排他工具栅栏；
- 工具派发边界、`UNKNOWN` 与恢复；
- 单一持久化终态。

## 2. 当前验收入口

```bash
bash scripts/verify-v3.sh
```

该兼容入口委托 `scripts/verify-s4.sh`，执行：

1. 源码与文档策略检查；
2. JDK 语法树中文 Javadoc 检查；
3. MySQL Context 与 Runtime durability Migration 静态契约检查；
4. 仓库工作区的 Git 空白错误与冲突标记检查；
5. Maven Enforcer；
6. 真实依赖下的主源码和测试源码编译；
7. JUnit/Surefire 与 Failsafe 生命周期。

V3 的确定性场景已经由 JUnit 包装并纳入 Reactor，断言失败会直接使构建失败。仓库不再包含伪造 SLF4J、Spring、Jackson、JUnit、Flyway 或 Testcontainers 类型的编译桩。

## 3. 外部能力

默认门禁不读取模型供应商 API Key，也不发起网络模型调用。MySQL Testcontainers 必须显式启用并单独报告：

```bash
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

“测试已编译”“测试被跳过”和“测试在真实容器中通过”是三种不同结论，不得混写。

## 4. 判定规则

历史 V3 文档中曾记录的离线编译结果已经失效。只有当前命令的零退出码、实际测试数量、跳过数量和外部环境执行情况可以形成验收结论；当前完整规则见 [S4.1 工程构建与验收门禁](S4-1-BUILD-ACCEPTANCE.md)。
