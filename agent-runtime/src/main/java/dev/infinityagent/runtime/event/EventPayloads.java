package dev.infinityagent.runtime.event;

import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import java.util.UUID;

/**
 * 生成不包含提示词、源码和工具正文的安全生命周期事件载荷。
 */
public final class EventPayloads {
    /**
     * 禁止实例化只提供静态安全事件载荷构造能力的工具类。
     */
    private EventPayloads() {
    }
    /**
     * 生成只包含单个安全文本字段的 JSON 载荷。
     */
    public static String text(String field, String value) {
        return "{\"" + escape(field) + "\":\"" + escape(value) + "\"}";
    }
    /**
     * 生成任务状态和尝试次数事件载荷。
     */
    public static String task(UUID taskId, String status, int attempt) {
        return "{\"taskId\":\"" + taskId
                + "\",\"status\":\"" + escape(status)
                + "\",\"attempt\":" + attempt + "}";
    }
    /**
     * 生成轮次启动事件载荷，并标记是否来自恢复执行。
     */
    public static String turnStarted(UUID taskId, boolean recovery) {
        return "{\"taskId\":\"" + taskId + "\",\"recovery\":" + recovery + "}";
    }
    /**
     * 生成步骤序号、任务尝试次数和快照指纹事件载荷。
     */
    public static String step(int stepNumber, int taskAttempt, String fingerprint) {
        return "{\"stepNumber\":" + stepNumber
                + ",\"taskAttempt\":" + taskAttempt
                + ",\"snapshotFingerprint\":\"" + escape(fingerprint) + "\"}";
    }
    /**
     * 生成模型请求的步骤、消息数、工具数和快照元数据载荷。
     */
    public static String modelRequest(
            int stepNumber,
            int attempt,
            int messageCount,
            int toolCount,
            String fingerprint
    ) {
        return "{\"stepNumber\":" + stepNumber
                + ",\"attempt\":" + attempt
                + ",\"messageCount\":" + messageCount
                + ",\"toolCount\":" + toolCount
                + ",\"snapshotFingerprint\":\"" + escape(fingerprint) + "\"}";
    }
    /**
     * 生成模型重试分类、失败次数和等待时长事件载荷。
     */
    public static String modelRetry(String kind, int failedAttempt, long delayMillis) {
        return "{\"kind\":\"" + escape(kind)
                + "\",\"failedAttempt\":" + failedAttempt
                + ",\"delayMillis\":" + delayMillis + "}";
    }
    /**
     * 把当前对象转换成另一层使用的稳定表示。
     */
    public static String toolCall(String callId, String toolName, String argumentsHash, int callIndex) {
        return "{\"callId\":\"" + escape(callId)
                + "\",\"toolName\":\"" + escape(toolName)
                + "\",\"argumentsHash\":\"" + escape(argumentsHash)
                + "\",\"callIndex\":" + callIndex + "}";
    }
    /**
     * 把当前对象转换成另一层使用的稳定表示。
     */
    public static String toolResult(String callId, String toolName, boolean success, String errorCode) {
        return "{\"callId\":\"" + escape(callId)
                + "\",\"toolName\":\"" + escape(toolName)
                + "\",\"success\":" + success
                + ",\"errorCode\":\"" + escape(errorCode == null ? "" : errorCode) + "\"}";
    }
    /**
     * 生成世界状态哈希变化和工作区版本事件载荷。
     */
    public static String worldStateChanged(
            String previousHash,
            String currentHash,
            String workspaceRevision
    ) {
        return "{\"previousHash\":\"" + escape(previousHash == null ? "" : previousHash)
                + "\",\"currentHash\":\"" + escape(currentHash)
                + "\",\"workspaceRevision\":\"" + escape(workspaceRevision) + "\"}";
    }
    /**
     * 生成任务中断原因和模型可见中断标记载荷。
     */
    public static String interruption(TaskAbortReason reason, String marker) {
        return "{\"reason\":\"" + reason.name()
                + "\",\"marker\":\"" + escape(marker) + "\"}";
    }
    /**
     * 生成取消请求来源和稳定中断原因事件载荷。
     */
    public static String cancellationRequested(TaskAbortReason reason, String source) {
        return "{\"reason\":\"" + reason.name()
                + "\",\"source\":\"" + escape(source) + "\"}";
    }
    /**
     * 生成恢复处置方式和判定原因事件载荷。
     */
    public static String recovery(String disposition, String reason) {
        return "{\"disposition\":\"" + escape(disposition)
                + "\",\"reason\":\"" + escape(reason) + "\"}";
    }
    /**
     * 生成稳定错误码和安全错误说明事件载荷。
     */
    public static String error(String code, String message) {
        return "{\"code\":\"" + escape(code)
                + "\",\"message\":\"" + escape(message) + "\"}";
    }

    /**
     * 转义 JSON 字符串中的反斜杠、引号、换行和控制字符。
     */
    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }
}
