#!/usr/bin/env bash
set -euo pipefail

# 历史兼容入口：V3 的架构回归由当前真实 Maven 测试集承接。
# 旧离线编译桩已经删除，避免伪造依赖类型或掩盖 Spring Boot/MySQL 集成问题。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "提示：verify-v3.sh 是历史兼容入口，正在执行当前真实工程门禁 verify-s4.sh。"
exec "${ROOT}/scripts/verify-s4.sh"
