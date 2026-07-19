#!/usr/bin/env bash
set -euo pipefail

# S4.1 只把真实 Maven 生命周期视为工程验收；历史编译桩已经删除。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

run_python() {
  if command -v python3 >/dev/null 2>&1; then
    python3 "$@"
  elif command -v python >/dev/null 2>&1; then
    python "$@"
  elif command -v py >/dev/null 2>&1; then
    py -3 "$@"
  else
    echo "需要 Python 3 执行源码策略门禁。" >&2
    return 1
  fi
}

run_python "${ROOT}/scripts/check-source-policy.py"
java "${ROOT}/scripts/JavaCommentAudit.java" "${ROOT}"
run_python "${ROOT}/scripts/mysql-context-contract.py"

# 仓库工作区额外检查空白错误和冲突标记；普通源码压缩包不依赖 Git 元数据。
if [[ -d "${ROOT}/.git" ]]; then
  git -C "${ROOT}" diff --check
fi

# 显式通过 sh 调用 Wrapper，不依赖 Git 是否保留脚本可执行位。
sh "${ROOT}/mvnw" -B -ntp clean verify

echo "S4.1 REAL BUILD GATE PASSED"
