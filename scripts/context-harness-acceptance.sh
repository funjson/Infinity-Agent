#!/usr/bin/env bash
set -euo pipefail

# 固定 UTF-8 输出，保证中文验收名称在不同宿主机中保持一致。
export LC_ALL=C.UTF-8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${ROOT}/.build/v3-runtime-acceptance"

if [[ ! -f "${BUILD_DIR}/.complete" ]]; then
  "${ROOT}/scripts/runtime-acceptance.sh" >/dev/null
fi

TEST_CP="${BUILD_DIR}/stubs:${BUILD_DIR}/logging:${BUILD_DIR}/domain:${BUILD_DIR}/model:${BUILD_DIR}/tool:${BUILD_DIR}/runtime:${BUILD_DIR}/fake"
mkdir -p "${BUILD_DIR}/test"
javac --release 21 -encoding UTF-8 -Xlint:all -Werror \
  -cp "${TEST_CP}" \
  -d "${BUILD_DIR}/test" \
  "${ROOT}/agent-runtime/src/test/java/dev/infinityagent/runtime/api/ContextHarnessAcceptanceMain.java"

java \
  -Dfile.encoding=UTF-8 \
  -Dsun.stdout.encoding=UTF-8 \
  -Dsun.stderr.encoding=UTF-8 \
  -cp "${TEST_CP}:${BUILD_DIR}/test" \
  dev.infinityagent.runtime.api.ContextHarnessAcceptanceMain
