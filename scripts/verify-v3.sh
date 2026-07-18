#!/usr/bin/env bash
set -euo pipefail

# 固定 UTF-8 编译和输出环境，确保中文注释及验收名称在不同宿主机上一致。
export LC_ALL=C.utf8

# Infinity Agent V3 的统一离线验收入口。
# 该门禁不依赖 Maven Central、Docker、MySQL 或真实模型，适合在受限环境快速验证交付包。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

cd "${ROOT}"

# 先执行结构和文档检查，尽早暴露包结构、Jackson 版本、日志或注释规范问题。
"${ROOT}/scripts/check-source-policy.py"

# 使用 JDK 语法树检查所有显式类型、构造器和方法均具有中文 Javadoc。
"${ROOT}/scripts/check-java-comments.sh"

# 编译 Runtime 核心并执行确定性的 Harness 行为矩阵。
"${ROOT}/scripts/runtime-acceptance.sh"

# 使用外部 API 编译桩继续编译 MySQL Store 与 Spring Boot 控制面。
"${ROOT}/scripts/compile-main-offline.sh"

# 编译全部 JUnit、MockMvc 与 MySQL 集成测试源码，检查分包迁移后的测试引用。
"${ROOT}/scripts/compile-tests-offline.sh"

# Git 空白检查只在源码包仍包含仓库元数据时执行，避免普通解压包被误判失败。
if [[ -d "${ROOT}/.git" ]]; then
  git -C "${ROOT}" diff --check
fi

echo "V3 OFFLINE GATE PASSED"
