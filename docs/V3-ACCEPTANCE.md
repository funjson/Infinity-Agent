# Infinity Agent V3 验收标准与结果

## 1. 验收目标

V3 的目标是把 Runtime 验证代码升级为可持续演进的 Spring Boot 4 工程基线，同时保持 Agent Runtime/Harness 行为不回退。

## 2. 自动化门禁

入口：

```bash
./scripts/verify-v3.sh
```

### 2.1 源码策略

- 所有 POM 可解析；
- 所有 Maven 模块具有中文 README；
- 主源码包名以 `dev.infinityagent` 开头；
- Runtime 根包不再平铺 Java 类型；
- 不存在 `com.fasterxml.jackson`；
- `AgentRuntimeConfiguration` 使用 Jackson 3 `JsonMapper`；
- 生产代码不直接写 stdout/stderr；
- 业务模块不直接调用 `LoggerFactory`；
- 所有命名类型、显式构造器、方法和枚举值具有中文说明；
- JDK 语法树门禁拒绝缺失 Javadoc、缺少中文或使用模板化说明的源码；
- MySQL 工具参数保持 `LONGTEXT` 原文；
- MySQL Store 实现工具终态 CAS 和中断派发边界关闭。

### 2.2 Java 注释语法树门禁

`scripts/check-java-comments.sh` 使用 JDK `JavacTask`、`DocTrees` 和 `TreePathScanner` 扫描全部主源码，覆盖：

- 顶层与嵌套的命名类、接口、记录和枚举；
- 所有显式构造器；
- 所有方法，包括私有辅助方法；
- 中文 Javadoc 内容，而不只检查注释标记是否存在。

### 2.3 Runtime 编译与行为验收

使用 Java 21：

```text
-Xlint:all -Werror
```

执行 25 个 Case：

1. Model → Tool → Model 基础闭环；
2. 可重试模型异常；
3. 模型可见 Tool 错误；
4. 非法 Tool 参数保留并返回模型；
5. 并行安全 Tool 重叠且结果有序；
6. 排他 Tool 全局屏障；
7. 同 Turn Steer；
8. 协作式中断；
9. Workspace 漂移阻止写操作；
10. 幂等崩溃恢复；
11. 非幂等恢复要求人工对账；
12. Tool Catalog 漂移阻止旧步骤重放；
13. 不可重试模型异常终结任务；
14. 幂等 Tool 超时作为模型可见错误；
15. 重复 Tool Call ID 被拒绝；
16. 有界调度背压；
17. 排队任务持续续租；
18. Recovery Claim 立即携带有效 Lease；
19. 等待并行栅栏不计入工具处理超时；
20. Fatal Tool 关闭同批全部调用；
21. 强制取消只有一个持久化终态；
22. 晚到成功不能覆盖 UNKNOWN；
23. 跨实例提交作为 Steer；
24. Lease Owner 观察远端中断；
25. 重启期间的中断补齐为 ABORTED。

### 2.4 全量主源码离线编译

通过最小外部 API 编译桩检查：

- SLF4J；
- Spring Boot 4 常用注解和 Web API；
- Spring JDBC 与事务接口；
- Jakarta Validation；
- Jackson 3。

该门禁验证包路径、方法签名和模块间引用，不替代真实依赖运行测试。

### 2.5 全量测试源码离线编译

`scripts/compile-tests-offline.sh` 使用最小编译桩编译全部测试源码，覆盖：

- JUnit Jupiter；
- Mockito；
- Spring MockMvc；
- Flyway；
- Spring JDBC 数据源；
- MySQL Testcontainers。

该门禁用于发现分包迁移后的测试 import、泛型和调用签名错误，不会执行测试逻辑，也不能证明 Spring MVC、Flyway、MySQL 或 Docker 的真实运行行为。

## 3. 本次执行结果

| 门禁 | 结果 |
|---|---|
| 源码策略检查 | 通过 |
| JDK 语法树中文 Javadoc 门禁 | 通过 |
| Java 21 `-Xlint:all -Werror` 核心编译 | 通过 |
| Runtime/Harness Case | 25/25 通过 |
| Store 与控制面主源码离线编译 | 通过 |
| 全部测试源码离线编译 | 通过 |
| Git 空白与冲突标记检查 | 通过 |
| Maven Wrapper 真实构建 | 未完成：交付环境无法解析 Maven 下载域名 |
| Docker、MySQL、Testcontainers | 未完成：交付环境没有 Docker 命令 |

自动化门禁的完整输出保存在 `V3-VERIFICATION-RESULT.txt`。Maven 和 Docker 的原始探测结果分别保存在 `V3-MAVEN-ENVIRONMENT.txt` 与 `V3-DOCKER-ENVIRONMENT.txt`。

## 4. 必须在接收方环境补充的验收

由于交付环境可能无法访问 Maven Central 或 Docker，以下命令应在有网络和 Docker 的开发环境执行：

```bash
./mvnw clean verify
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify
docker compose up -d mysql
./mvnw -pl control-plane -am spring-boot:run
```

## 5. 验收判定

V3 源码包只有在 `verify-v3.sh` 全部通过后生成。Maven、Testcontainers 和 Spring Boot 实际启动结果会在交付说明中单独标记，不以离线编译冒充真实运行验证。
