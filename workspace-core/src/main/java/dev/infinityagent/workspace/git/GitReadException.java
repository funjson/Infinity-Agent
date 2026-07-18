
package dev.infinityagent.workspace.git;

/**
 * 表示固定 Git 只读命令无法完成或输出不符合预期。
 */
public final class GitReadException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /**
     * 创建不包含底层异常的 Git 读取失败。
     *
     * @param message 可安全返回给模型的说明
     */
    public GitReadException(String message) {
        super(message);
    }

    /**
     * 创建包含底层异常的 Git 读取失败。
     *
     * @param message 可安全返回给模型的说明
     * @param cause 底层异常
     */
    public GitReadException(String message, Throwable cause) {
        super(message, cause);
    }
}
