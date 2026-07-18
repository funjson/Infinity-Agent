#!/usr/bin/env bash
set -euo pipefail

# 兼容旧调用入口。V3 已替代阶段二门禁，所有检查统一委托给 verify-v3.sh。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
echo "提示：verify-phase2.sh 已废弃，正在执行 verify-v3.sh。"
exec "${ROOT}/scripts/verify-v3.sh"
