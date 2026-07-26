package dev.infinityagent.appserver.protocol;

import java.util.List;
import java.util.Objects;

/**
 * 返回 App Server 版本、运行平台和连接能力。
 *
 * @param serverVersion 服务端版本
 * @param protocolVersion 协议版本
 * @param platformFamily 平台族
 * @param capabilities 当前连接可用能力
 */
public record InitializeResult(
        String serverVersion,
        int protocolVersion,
        String platformFamily,
        List<String> capabilities
) {
    /** 固化响应集合，防止调用方在发送期间修改能力列表。 */
    public InitializeResult {
        Objects.requireNonNull(serverVersion, "serverVersion 不能为空");
        Objects.requireNonNull(platformFamily, "platformFamily 不能为空");
        capabilities = List.copyOf(Objects.requireNonNull(capabilities, "capabilities 不能为空"));
    }
}
