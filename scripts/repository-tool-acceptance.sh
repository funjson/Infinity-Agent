#!/usr/bin/env bash
set -euo pipefail

# 通过 Surefire 执行 tools-repository 及其依赖的完整测试集。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sh "${ROOT}/mvnw" -B -ntp -pl tools-repository -am test
