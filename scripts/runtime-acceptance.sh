#!/usr/bin/env bash
set -euo pipefail

# 运行 Runtime 模块及其依赖的完整 JUnit/Surefire 测试集。
# 不通过关闭 failIfNoTests 或 failIfNoSpecifiedTests 掩盖验收类缺失。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sh "${ROOT}/mvnw" -B -ntp -pl agent-runtime -am test
