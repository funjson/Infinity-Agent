#!/usr/bin/env bash
set -euo pipefail

# 历史兼容入口：阶段三之后的现行源码只接受真实 Maven 生命周期验收。
# 该脚本不再模拟 OpenAI SDK、Spring 或测试框架，也不再维护另一套编译语义。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "提示：verify-s3.sh 是历史兼容入口，正在执行当前真实工程门禁 verify-s4.sh。"
exec "${ROOT}/scripts/verify-s4.sh"
