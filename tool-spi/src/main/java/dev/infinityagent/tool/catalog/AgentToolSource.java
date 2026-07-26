package dev.infinityagent.tool.catalog;

import dev.infinityagent.tool.AgentTool;

import java.util.Collection;

/**
 * 从 MCP 或其他外部目录加载一组 Agent 工具。
 *
 * <p>来源只负责发现和协议适配，返回工具仍必须经过统一 Tool Runtime、Policy、
 * Approval、并行栅栏和执行账本。</p>
 */
@FunctionalInterface
public interface AgentToolSource {
    /** 发现当前来源可用的工具快照。 */
    Collection<? extends AgentTool> loadTools();
}
