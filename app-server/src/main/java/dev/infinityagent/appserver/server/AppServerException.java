package dev.infinityagent.appserver.server;

/**
 * 表示能够稳定映射为 JSON-RPC 错误的协议异常。
 */
public final class AppServerException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int code;

    /**
     * 创建不携带敏感业务正文的协议异常。
     *
     * @param code JSON-RPC 错误码
     * @param message 客户端安全消息
     */
    public AppServerException(int code, String message) {
        super(message);
        this.code = code;
    }

    /** 返回 JSON-RPC 错误码。 */
    public int code() {
        return code;
    }
}
