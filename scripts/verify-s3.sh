#!/usr/bin/env bash
set -euo pipefail

# 阶段三门禁在 V3 工程质量和 Runtime 验收之上，增加真实模型协议适配编译检查。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

"${ROOT}/scripts/check-source-policy.py"
"${ROOT}/scripts/check-java-comments.sh"
"${ROOT}/scripts/runtime-acceptance.sh"
"${ROOT}/scripts/compile-model-openai-offline.sh"
"${ROOT}/scripts/compile-main-offline.sh"
"${ROOT}/scripts/compile-tests-offline.sh"

echo "S3 OFFLINE GATE PASSED"
