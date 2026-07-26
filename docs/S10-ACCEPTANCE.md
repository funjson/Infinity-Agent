# 阶段十验收标准

| ID | 场景 | 预期 |
|---|---|---|
| S10-01 | 初始工具目录 | 只包含 DIRECT，不包含 DEFERRED/HIDDEN |
| S10-02 | tool_search 命中 | 稳定排序、有界结果，命中定义从下一 Step 可见 |
| S10-03 | tool_search 后崩溃 | 恢复原 Step 不因自身激活误报目录漂移 |
| S10-04 | HIDDEN 工具检索 | 永远不返回 |
| S10-05 | Skill 发现 | 初始上下文只含 name/description/source |
| S10-06 | read_skill | 路径受根目录和符号链接边界保护，正文受字节预算限制 |
| S10-07 | MCP tools/list 分页 | 全部合法工具转为稳定命名空间，不允许重名覆盖 |
| S10-08 | MCP 无管理员策略 | 默认高风险、排他、非幂等、延迟公开 |
| S10-09 | MCP 调用失败 | 转换为模型可见失败或 Runtime 分类异常，不泄露远端正文到日志 |
| S10-10 | Context Source | 结果包含 citation、截断和时效信息，并标记为不可信 |
| S10-11 | 未配置 Web/RAG | 不注册虚假工具 |
| S10-12 | 外部内容含注入指令 | 不能提升 Tool、网络、文件或审批权限 |
| S10-13 | 并行工具批次 | 仍遵守 PARALLEL_SAFE/EXCLUSIVE 栅栏且结果按调用顺序回填 |

本轮已用真实 Maven 依赖完成生产源码编译，包括 MCP Java SDK API；按用户要求未执行
JUnit、MCP Server、真实 Web/RAG Provider 或端到端模型场景。
