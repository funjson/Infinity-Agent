#!/usr/bin/env bash
set -euo pipefail

# Java 源文件模式不依赖临时响应文件，因此同一实现可在 Linux、macOS 和 Git Bash 中运行。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
java "${ROOT}/scripts/JavaCommentAudit.java" "${ROOT}"
