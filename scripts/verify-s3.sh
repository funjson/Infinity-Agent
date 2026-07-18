#!/usr/bin/env bash
set -euo pipefail

export LC_ALL=C.utf8
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}"

"${ROOT}/scripts/check-source-policy.py"
"${ROOT}/scripts/check-java-comments.sh"
"${ROOT}/scripts/runtime-acceptance.sh"
"${ROOT}/scripts/compile-model-openai-offline.sh"
"${ROOT}/scripts/compile-main-offline.sh"
"${ROOT}/scripts/compile-tests-offline.sh"

if [[ -d "${ROOT}/.git" ]]; then
  git -C "${ROOT}" diff --check
fi

echo "S3 OFFLINE GATE PASSED"
