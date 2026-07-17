package dev.infinityagent.runtime.tool;

import dev.infinityagent.tool.execution.ToolResult;

import java.util.List;
import java.util.Objects;

/**
 * 封装一个模型步骤中全部工具调用的有序结果。
 */
public record ToolBatchResult(List<ToolResult> orderedResults) {
    /**
     * 复制并校验有序工具结果，防止调用方修改已经完成的批次。
     */
    public ToolBatchResult {
        orderedResults = List.copyOf(Objects.requireNonNull(orderedResults, "orderedResults must not be null"));
    }
}
