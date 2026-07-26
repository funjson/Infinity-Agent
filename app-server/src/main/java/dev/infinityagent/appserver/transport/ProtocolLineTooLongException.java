package dev.infinityagent.appserver.transport;

import java.io.IOException;

/**
 * 表示客户端输入行超过连接允许的内存边界。
 */
public final class ProtocolLineTooLongException extends IOException {
    private static final long serialVersionUID = 1L;

    /** 创建输入超限异常。 */
    public ProtocolLineTooLongException() {
        super("JSON-RPC 输入行超过允许大小");
    }
}
