package dev.infinityagent.domain.task;

/**
 * 定义 Steer 输入在持久化收件箱中的处理状态。
 *
 * <p>该状态对应 Codex Active Turn 中“先入队、再由 Turn Loop 在安全点吸收”的语义。
 * MySQL 实现不会通过删除记录表示消费完成，因此进程崩溃后仍能区分尚未处理、正在
 * 处理和已经写入 Transcript 的输入。</p>
 */
public enum InputStatus {
    /** 输入已经持久化，尚未被 Agent Loop 认领。 */
    PENDING,
    /** 输入已经被当前任务尝试认领，尚未完成 Transcript 写入。 */
    CLAIMED,
    /** 输入及其可观察事件已经原子写入持久化历史。 */
    APPLIED
}
