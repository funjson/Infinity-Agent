#!/usr/bin/env bash
set -euo pipefail

export LC_ALL=C.utf8
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${ROOT}/.build/s4-workspace-acceptance"

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/main" "${BUILD_DIR}/test"
find "${ROOT}/workspace-core/src/main/java" -name '*.java' -print | sort > "${BUILD_DIR}/main-sources.txt"

javac -encoding UTF-8 -Xlint:all -Werror \
  -d "${BUILD_DIR}/main" \
  @"${BUILD_DIR}/main-sources.txt"

javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${BUILD_DIR}/main" \
  -d "${BUILD_DIR}/test" \
  "${ROOT}/workspace-core/src/test/java/dev/infinityagent/workspace/WorkspacePhase4AcceptanceMain.java"

java \
  -Dfile.encoding=UTF-8 \
  -Dsun.stdout.encoding=UTF-8 \
  -Dsun.stderr.encoding=UTF-8 \
  -cp "${BUILD_DIR}/main:${BUILD_DIR}/test" \
  dev.infinityagent.workspace.WorkspacePhase4AcceptanceMain
