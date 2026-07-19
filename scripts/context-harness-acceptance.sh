#!/usr/bin/env bash
set -euo pipefail

# Context Harness 与 Runtime 共享 SessionTask、Step 和 Store 语义，因此执行完整 Runtime 测试集。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sh "${ROOT}/mvnw" -B -ntp -pl agent-runtime -am test
