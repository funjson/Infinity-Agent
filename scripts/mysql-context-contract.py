#!/usr/bin/env python3
"""验证阶段四 MySQL 工作区与 Context Snapshot 的静态持久化契约。"""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]


def require(path: Path, fragments: list[str]) -> None:
    """要求指定文件同时包含所有关键片段。"""
    text = path.read_text(encoding="utf-8")
    missing = [fragment for fragment in fragments if fragment not in text]
    if missing:
        joined = ", ".join(missing)
        raise AssertionError(f"{path.relative_to(ROOT)} 缺少契约片段：{joined}")


def main() -> int:
    """执行 Migration、Store 和集成测试三层静态契约检查。"""
    require(
        ROOT / "store-mysql/src/main/resources/db/migration/V3__bind_thread_workspace.sql",
        ["workspace_id", "working_directory", "idx_agent_thread_workspace"],
    )
    require(
        ROOT / "store-mysql/src/main/resources/db/migration/V4__create_context_snapshots.sql",
        [
            "CREATE TABLE agent_context_snapshot",
            "CREATE TABLE agent_context_section",
            "PRIMARY KEY (step_id)",
            "UNIQUE KEY uk_agent_context_section_id",
            "ON DELETE CASCADE",
        ],
    )
    require(
        ROOT / "store-mysql/src/main/java/dev/infinityagent/store/mysql/repository/MySqlAgentStateStore.java",
        [
            "saveWorldStateSnapshot",
            "findWorldStateSnapshot",
            "findLatestCompletedWorldStateSnapshot",
            "workspace_id",
            "working_directory",
        ],
    )
    require(
        ROOT / "store-mysql/src/test/java/dev/infinityagent/store/mysql/MySqlAgentStateStoreIT.java",
        [
            "WorkspaceRef workspaceRef",
            "saveWorldStateSnapshot",
            "findWorldStateSnapshot",
            "findLatestCompletedWorldStateSnapshot",
        ],
    )
    print("S4 MYSQL CONTEXT CONTRACT PASSED")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except AssertionError as failure:
        print(f"S4 MYSQL CONTEXT CONTRACT FAILED: {failure}", file=sys.stderr)
        raise SystemExit(1)
