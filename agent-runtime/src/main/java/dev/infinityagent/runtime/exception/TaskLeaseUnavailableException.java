package dev.infinityagent.runtime.exception;

/**
 * 表示当前调度器无法获得任务或 Thread 的独占执行租约。
 */
public final class TaskLeaseUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /**
     * 创建任务租约获取失败异常，阻止当前节点重复执行同一任务。
     */
    public TaskLeaseUnavailableException(String message) {
        super(message);
    }
}
