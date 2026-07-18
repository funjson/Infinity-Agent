#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(git rev-parse --show-toplevel)"
DELIVERY_DIR="$ROOT_DIR/delivery/phase4"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

PATCH_XZ="$TMP_DIR/Infinity-Agent-Phase4.patch.xz"
PATCH_FILE="$TMP_DIR/Infinity-Agent-Phase4.patch"
EXPECTED_SHA="b4755b96bbf4e304d353ed9de4561dfbd2539b4cfb67771fd2b23d5ef82fea53"

# 固定按名称顺序合并分片，避免文件系统目录顺序导致补丁损坏。
cat "$DELIVERY_DIR"/part-00 \
    "$DELIVERY_DIR"/part-01 \
    "$DELIVERY_DIR"/part-02 \
    "$DELIVERY_DIR"/part-03 \
    "$DELIVERY_DIR"/part-04 \
    | base64 --decode > "$PATCH_XZ"

ACTUAL_SHA="$(sha256sum "$PATCH_XZ" | awk '{print $1}')"
if [[ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]]; then
    echo "阶段四补丁校验失败：expected=$EXPECTED_SHA actual=$ACTUAL_SHA" >&2
    exit 1
fi

xz --decompress --stdout "$PATCH_XZ" > "$PATCH_FILE"

# 先只检查，确保当前工作树与 dev-s3 基线兼容；检查通过后再写入索引和工作树。
git -C "$ROOT_DIR" apply --check "$PATCH_FILE"
git -C "$ROOT_DIR" apply --index "$PATCH_FILE"

echo "阶段四源码已展开到当前工作树，请执行 ./scripts/verify-s4.sh"
