package dev.infinityagent.domain.transcript;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 表示可跨模型厂商重建请求上下文的持久化会话条目。
 */
public record TranscriptEntry(
        long sequence,
        UUID publicId,
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        TranscriptEntryType type,
        String callId,
        String toolName,
        Boolean success,
        ProviderStateRef providerState,
        String content,
        Instant createdAt
) {
    /**
     * 校验会话记录的顺序号、关联标识、条目类型和模型可见正文，确保追加式历史可以稳定重放。
     */
    public TranscriptEntry {
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(content, "content must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must be non-negative");
        }
        if ((type == TranscriptEntryType.ASSISTANT_TOOL_CALL
                || type == TranscriptEntryType.TOOL_RESULT)
                && (isBlank(callId) || isBlank(toolName))) {
            throw new IllegalArgumentException("tool transcript entries require callId and toolName");
        }
        if (type == TranscriptEntryType.TOOL_RESULT && success == null) {
            throw new IllegalArgumentException("tool result transcript entries require success");
        }
        if (type == TranscriptEntryType.PROVIDER_STATE && providerState == null) {
            throw new IllegalArgumentException("provider state transcript entries require metadata");
        }
        if (type != TranscriptEntryType.PROVIDER_STATE && providerState != null) {
            throw new IllegalArgumentException("only provider state transcript entries may carry metadata");
        }
    }

    /**
     * 兼容不携带供应商状态的普通 Transcript 构造。
     */
    public TranscriptEntry(
            long sequence,
            UUID publicId,
            UUID threadId,
            UUID turnId,
            UUID taskId,
            UUID stepId,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant createdAt
    ) {
        this(sequence, publicId, threadId, turnId, taskId, stepId, type,
                callId, toolName, success, null, content, createdAt);
    }

    /**
     * 判断文本是否为空、空字符串或仅包含空白字符。
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
