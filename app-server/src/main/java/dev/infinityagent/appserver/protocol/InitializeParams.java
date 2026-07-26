package dev.infinityagent.appserver.protocol;

import java.util.Objects;

/**
 * 描述连接建立后的首次初始化请求。
 *
 * @param clientInfo 客户端身份
 * @param protocolVersion 客户端支持的协议版本
 */
public record InitializeParams(ClientInfo clientInfo, int protocolVersion) {
    /** 校验初始化参数和当前唯一支持的协议版本。 */
    public InitializeParams {
        Objects.requireNonNull(clientInfo, "clientInfo 不能为空");
        if (protocolVersion != 1) {
            throw new IllegalArgumentException("当前只支持协议版本 1");
        }
    }
}
