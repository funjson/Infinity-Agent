package dev.infinityagent.mcp;

import java.util.Map;

/**
 * 隔离 MCP SDK 的 Map/Content 数据与具体 JSON 实现。
 */
public interface McpJsonCodec {
    /** 把模型生成参数严格解析为对象 Map。 */
    Map<String, Object> decodeArguments(String argumentsJson);

    /** 把 MCP Schema 或结果对象编码为稳定 JSON。 */
    String encode(Object value);
}
