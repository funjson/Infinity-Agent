# S4.1 工程构建与验收门禁

> 本门禁继续作为阶段四正式入口。S4.2 新增测试会由同一个 Maven `clean verify` 生命周期
> 执行；具体用例见 `S4-2-ACCEPTANCE.md`。

## 1. 目的

S4.1 不增加 Agent 产品能力。本阶段把已有 Runtime、模型适配、Context Harness 和仓库工具接入可重复的真实工程门禁，纠正此前“离线编译桩通过即视为阶段通过”的偏差。

## 2. 正式门禁

Windows：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-s4.ps1
```

Linux 或 macOS：

```bash
bash scripts/verify-s4.sh
```

两个入口执行相同流程：

1. 工程源码与文档策略检查；
2. 基于 JDK 编译器语法树的中文 Javadoc 检查；
3. MySQL Context 与 Runtime durability Migration 静态契约检查；
4. 仓库工作区的 Git 空白错误与冲突标记检查；
5. Maven Enforcer；
6. 真实依赖下的主源码和测试源码编译；
7. JUnit/Surefire 单元测试与场景验收；
8. Failsafe 集成测试生命周期。

控制面测试还会解析实际 `application.yml` 的关键层级，并验证“未启用真实供应商时启动失败、
显式配置供应商和可信基础指令时创建统一路由、缺少基础指令时失败关闭”的生产配置语义。
测试使用不可路由地址且不发起网络请求，不读取开发机 API Key，也不把基础指令正文写入报告。

只有命令退出码为零时，才能记录“真实工程门禁通过”。

## 3. Maven 基线

- Java：21；
- Maven：3.9.6 或更高，Wrapper 固定 3.9.16；
- OpenAI Java SDK：4.43.0；
- RE2J：1.8，由父 POM 统一管理。它是 Infinity Agent 的 Java 正则安全适配，不是 Codex 原生依赖；
- Spring Boot：4.1.0；
- Testcontainers：2.0.5。

Enforcer 检查 Java/Maven 版本、重复依赖声明和依赖收敛。默认要求包含测试源码的模块至少被 Surefire
发现一个测试；`model-spi` 已通过真实 JUnit 验证请求安全摘要，不再使用“纯契约模块无测试”豁免。

## 4. 场景测试接入

原有 `RuntimeAcceptanceMain`、`ContextHarnessAcceptanceMain`、`WorkspacePhase4AcceptanceMain` 和 `RepositoryToolContractAcceptanceMain` 保留可读的场景编排，但由对应 JUnit Test 调用。因此任何断言、并发等待或资源清理失败都会使 Surefire 和整个 Reactor 失败。

以下用例共同固定控制面与 Runtime 的新边界：

- `AgentFacadeTest#合法提交不会在Facade重复查询Thread`：Facade 只构造统一命令并委托 Runtime，不预读 Thread；
- `AgentRuntimeTest#missingThreadIsRejectedAtRuntimeBoundary`：Runtime 在创建 Submission Loop 前拒绝缺失 Thread；
- `ThreadControllerTest#缺失Thread返回稳定404`：控制面把 Runtime 稳定异常映射为 404，且不回显内部标识。

这些用例已加入源码，但本轮按用户要求没有执行，不能据此记录为已通过。

单独执行场景时也必须通过 Maven：

```bash
bash scripts/runtime-acceptance.sh
bash scripts/context-harness-acceptance.sh
bash scripts/workspace-acceptance.sh
bash scripts/repository-tool-acceptance.sh
```

这些脚本执行对应模块及其上游依赖的完整测试集，不使用 `failIfNoTests` 或 `failIfNoSpecifiedTests` 绕过测试发现，也不再生成第三方 API 编译桩。

## 5. MySQL 与外部能力

默认 `clean verify` 会编译 MySQL Testcontainers 测试；没有显式启用时该测试被跳过。实际数据库验收命令为：

```bash
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

Windows PowerShell：

```powershell
$env:RUN_MYSQL_TESTS='true'
.\mvnw.cmd -B -ntp -pl store-mysql -am verify
```

必须分别报告“测试已编译”“测试被跳过”和“测试在真实容器中通过”，不能合并表述。

DeepSeek、GLM 等真实供应商测试不属于本门禁的默认组成部分。只有明确执行协议集成测试时才读取环境凭证，且测试报告不得包含凭证或完整请求正文。

当前 Migration 基线为 V1 至 V9。V8 冻结 Task 的可信基础指令，V9 仅删除早期版本遗留、
且从未参与真实采样或恢复裁决的 Task 级工作区修订字段；不得回改已经发布的 V2 Migration。

## 6. 已删除的历史离线编译桩

历史版本曾通过本地伪造第三方 API 类型来编译源码。这种方式无法证明真实依赖、Spring Boot、Flyway、MySQL 或测试框架能够工作，也会形成第二套不完整的类型契约。因此相关编译桩已经删除，所有兼容验收入口统一委托当前真实 Maven 门禁，不允许重新引入。

## 7. 当前结论记录规则

验收报告必须包含：

- 实际执行的完整命令；
- Git Commit 或工作区版本；
- Java、Maven、操作系统版本；
- 测试执行、失败、错误和跳过数量；
- MySQL、Docker、真实供应商测试是否实际运行；
- 未通过项及其真实原因。

历史 `docs/S4-VERIFICATION-RESULT.txt` 只说明旧结论为何失效，不能作为 S4.1 真实构建结果引用。

本轮最后一次收口后按用户要求不再运行测试。当前交接状态以
`docs/S4-1-VERIFICATION-RESULT.md` 为准；只有用户重新执行正式门禁并记录实际结果后，
才能把该文件更新为“验收通过”。
