package dev.infinityagent.tools.execution.diff;

/**
 * 表示当前 Turn 的聚合文件差异是否仍然可信。
 */
public enum TurnDiffState {
    /** 尚未收到能够改变最终文件状态的精确补丁。 */
    EMPTY,
    /** 已根据 Worker 确认的精确补丁聚合出本轮净变化。 */
    EXACT,
    /** 出现无法精确描述的写操作，旧差异已经清除且本轮不再继续追踪。 */
    INVALIDATED
}
