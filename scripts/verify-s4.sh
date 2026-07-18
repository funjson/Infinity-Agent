#!/usr/bin/env bash
set -euo pipefail

# 阶段四门禁同时覆盖工程规范、Runtime 回归、Context Harness、工作区安全和离线编译。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

"${ROOT}/scripts/check-source-policy.py"
"${ROOT}/scripts/check-java-comments.sh"
"${ROOT}/scripts/runtime-acceptance.sh"
"${ROOT}/scripts/context-harness-acceptance.sh"
"${ROOT}/scripts/workspace-acceptance.sh"
"${ROOT}/scripts/mysql-context-contract.py"

# 主源码编译会先编译 model-openai；仓库工具契约放在其后，避免重复构建编译桩。
"${ROOT}/scripts/compile-main-offline.sh"
"${ROOT}/scripts/repository-tool-acceptance.sh"
"${ROOT}/scripts/compile-tests-offline.sh"

echo "S4 OFFLINE GATE PASSED"
