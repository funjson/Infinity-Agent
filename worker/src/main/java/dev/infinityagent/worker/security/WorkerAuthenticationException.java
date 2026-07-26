package dev.infinityagent.worker.security;

import java.io.Serial;

/**
 * 表示 Worker 内部接口认证失败，不携带请求 Token。
 */
public final class WorkerAuthenticationException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    /** 创建固定认证失败异常。 */
    public WorkerAuthenticationException() {
        super("Worker 内部接口认证失败");
    }
}
