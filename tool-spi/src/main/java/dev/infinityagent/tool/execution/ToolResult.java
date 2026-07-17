package dev.infinityagent.tool.execution;

import dev.infinityagent.tool.exception.ToolFailureKind;
import java.util.Objects;

/**
 * 封装工具成功、模型可见失败、取消或上下文漂移结果。
 */
public record ToolResult(
        String callId,
        boolean success,
        String output,
        String errorCode,
        String errorMessage,
        ToolFailureKind failureKind
) {
    /**
     * 校验工具结果的调用标识，并保证成功结果与失败字段之间保持一致。
     */
    public ToolResult {
        callId = requireText(callId, "callId");
        output = output == null ? "" : output;
        if (success) {
            if (failureKind != null || errorCode != null || errorMessage != null) {
                throw new IllegalArgumentException("successful tool result cannot contain failure metadata");
            }
        } else {
            Objects.requireNonNull(failureKind, "failureKind must not be null for a failure");
            errorCode = requireText(errorCode, "errorCode");
            errorMessage = requireText(errorMessage, "errorMessage");
        }
    }
    /**
     * 创建工具成功结果。
     */
    public static ToolResult success(String callId, String output) {
        return new ToolResult(callId, true, output, null, null, null);
    }

        /**
     * 创建可回传给模型的普通失败结果，供模型根据错误码继续修正。
     */
    public static ToolResult failure(String callId, String code, String message) {
        return modelVisibleFailure(callId, code, message);
    }
    /**
     * 创建可回传给模型并允许其修正的工具失败结果。
     */
    public static ToolResult modelVisibleFailure(String callId, String code, String message) {
        return new ToolResult(callId, false, "", code, message, ToolFailureKind.MODEL_VISIBLE);
    }
    /**
     * 创建会终止当前任务的致命工具结果。
     */
    public static ToolResult fatal(String callId, String code, String message) {
        return new ToolResult(callId, false, "", code, message, ToolFailureKind.FATAL);
    }
    /**
     * 创建由任务中断产生的工具取消结果。
     */
    public static ToolResult cancelled(String callId, String message) {
        return new ToolResult(
                callId,
                false,
                "",
                "TOOL_CANCELLED",
                message,
                ToolFailureKind.CANCELLED
        );
    }
    /**
     * 创建由上下文或 Workspace 漂移产生的工具失败结果。
     */
    public static ToolResult staleContext(String callId, String message) {
        return new ToolResult(
                callId,
                false,
                "",
                "STALE_STEP_CONTEXT",
                message,
                ToolFailureKind.STALE_CONTEXT
        );
    }

        /**
     * 返回模型可见结果；成功时返回输出正文，失败时返回稳定错误码和错误说明。
     */
    public String modelOutput() {
        return success ? output : errorCode + ": " + errorMessage;
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
