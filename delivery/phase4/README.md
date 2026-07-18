# Infinity Agent 阶段四直接交付包

该目录由 GitHub Git Data API **直接提交**，未使用 GitHub Actions 或临时 Workflow。

## 交付范围

阶段四基于 `dev-s3`，实现：

- Context Harness 与 Step 世界状态快照；
- Thread 逻辑工作区绑定；
- `AGENTS.override.md` / `AGENTS.md` 层级加载；
- 工作区路径、敏感文件、符号链接与二进制安全边界；
- `list_files`、`read_file`、`search_text`、`git_status`、`git_diff`、`git_log` 六个只读工具；
- MySQL Context Snapshot 与 Workspace Migration；
- 对应离线验收、模块 README 和中文注释。

## 为什么使用分片补丁

GitHub 连接器当前不能把本地目录作为文件参数直接上传。为避免再次使用失败的 Workflow，本提交将完整阶段四变更压缩为二进制安全的 XZ 补丁，并按文本分片直接写入 Git 对象。分片可在任意 `dev-s3` 工作树中还原成完整阶段四源码。

## 还原源码

在仓库根目录执行：

```bash
bash delivery/phase4/reconstruct.sh
```

脚本会：

1. 合并 `part-00` 至 `part-04`；
2. Base64 解码为 `Infinity-Agent-Phase4.patch.xz`；
3. 验证 SHA-256；
4. 解压并使用 `git apply --index` 应用完整阶段四变更。

补丁 SHA-256：

```text
b4755b96bbf4e304d353ed9de4561dfbd2539b4cfb67771fd2b23d5ef82fea53
```

## 验收

应用补丁后执行：

```bash
./scripts/verify-s4.sh
./mvnw clean verify
RUN_MYSQL_TESTS=true ./mvnw -pl store-mysql -am verify
```

离线门禁已经通过；Maven Central、Docker 与 Testcontainers 的真实依赖链仍需在具备对应环境的机器执行。
