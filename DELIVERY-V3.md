# Infinity Agent V3 历史交付说明

> 本文件用于说明 V3 的历史范围，不是当前验收报告。当前分支只接受
> [S4.1 真实工程门禁](docs/S4-1-BUILD-ACCEPTANCE.md) 的结果。

## 1. 历史版本

```text
Project：Infinity Agent（无限 Agent）
Version：0.3.0-SNAPSHOT
Java：21
Spring Boot：4.1.0
Database：MySQL 8.4
Logging：InfinityLogger + SLF4J + Logback
JSON：Jackson 3
```

## 2. V3 建立的工程基线

- 修正 Spring Boot 4 与 Jackson 3 `JsonMapper` 的依赖边界；
- 建立 `InfinityLogger`、Logback 与 MDC 日志上下文；
- 按 Submission、Scheduler、Harness、Tool、Recovery 等职责整理 Runtime 包结构；
- 为公开类型、方法、枚举值和关键状态分支补充中文说明；
- 为各 Maven 模块建立中文 README；
- 建立确定性 Runtime/Harness 场景测试。

V3 当时使用过伪造第三方 API 的编译方式。该方式不能证明真实依赖或框架集成有效，相关脚本已经删除，旧“通过”记录也不再作为任何现行阶段的验收证据。

## 3. 当前如何回归 V3 能力

历史入口仍可调用，但会直接委托当前真实门禁：

```bash
bash scripts/verify-v3.sh
```

其实际执行内容是源码策略、中文 Javadoc、MySQL 静态契约和真实 Maven `clean verify`。需要真实 MySQL 事务验证时另行执行：

```bash
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

不读取 DeepSeek、GLM 或其他供应商凭证，也不发起真实模型请求。

## 4. 历史边界

V3 尚未包含真实模型多协议 Adapter、Context Harness、仓库只读工具与 Docker Sandbox；这些能力由后续阶段演进。V3 的架构结论以当前代码和测试能够证明的部分为准，不使用旧环境限制文本推导通过结论。
