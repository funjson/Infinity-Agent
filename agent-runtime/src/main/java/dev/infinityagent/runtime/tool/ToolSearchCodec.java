package dev.infinityagent.runtime.tool;

import dev.infinityagent.tool.AgentTool;

import java.util.List;

/**
 * 隔离 tool_search JSON 参数与 Runtime 工具目录。
 */
public interface ToolSearchCodec {
    /** 严格解析模型搜索参数。 */
    ToolSearchQuery decode(String argumentsJson);

    /** 编码紧凑搜索结果，不返回完整 JSON Schema。 */
    String encode(List<AgentTool> tools);
}
