#!/usr/bin/env bash
set -euo pipefail

export LC_ALL=C.utf8
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_BUILD="${ROOT}/.build/v3-runtime-acceptance"
MAIN_BUILD="${ROOT}/.build/v3-main-compile"
BUILD_DIR="${ROOT}/.build/s4-repository-tool-acceptance"

if [[ ! -f "${CORE_BUILD}/.complete" ]]; then
  "${ROOT}/scripts/runtime-acceptance.sh" >/dev/null
fi
if [[ ! -f "${MAIN_BUILD}/repository-tools/dev/infinityagent/tools/repository/tool/ListFilesTool.class" ]]; then
  "${ROOT}/scripts/compile-main-offline.sh" >/dev/null
fi

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}"
CP="${CORE_BUILD}/domain:${CORE_BUILD}/tool:${MAIN_BUILD}/stubs:${MAIN_BUILD}/workspace:${MAIN_BUILD}/repository-tools"

javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${CP}" \
  -d "${BUILD_DIR}" \
  "${ROOT}/tools-repository/src/test/java/dev/infinityagent/tools/repository/RepositoryToolContractAcceptanceMain.java"

java -cp "${CP}:${BUILD_DIR}" \
  dev.infinityagent.tools.repository.RepositoryToolContractAcceptanceMain
