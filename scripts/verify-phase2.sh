#!/usr/bin/env bash
set -euo pipefail

# 历史兼容入口：阶段二 Runtime 回归已经纳入当前 Maven/JUnit 测试集。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "提示：verify-phase2.sh 是历史兼容入口，正在执行当前真实工程门禁 verify-s4.sh。"
exec "${ROOT}/scripts/verify-s4.sh"
