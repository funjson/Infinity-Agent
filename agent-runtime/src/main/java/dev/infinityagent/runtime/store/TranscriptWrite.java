package dev.infinityagent.runtime.store;

import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.domain.transcript.ProviderStateRef;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 描述一次待追加的模型可见 Transcript 写入。
 *
 * <p>该值对象只承载追加内容；Thread、Turn、Task、Step 与 task attempt 由包含它的
 * 聚合命令统一提供，避免调用方在同一事务中混入其他任务的数据。</p>
 */
public record TranscriptWrite(
        UUID publicId,
        TranscriptEntryType type,
        String callId,
        String toolName,
        Boolean success,
        ProviderStateRef providerState,
        String content,
        Instant createdAt
) {
    /** 校验追加记录的稳定标识、类型、正文和时间。 */
    public TranscriptWrite {
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(content, "content must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (type == TranscriptEntryType.PROVIDER_STATE && providerState == null) {
            throw new IllegalArgumentException("provider state write requires metadata");
        }
        if (type != TranscriptEntryType.PROVIDER_STATE && providerState != null) {
            throw new IllegalArgumentException("only provider state write may carry metadata");
        }
    }

    /**
     * 兼容普通 Transcript 写入；供应商状态必须使用完整构造器。
     */
    public TranscriptWrite(
            UUID publicId,
            TranscriptEntryType type,
            String callId,
            String toolName,
            Boolean success,
            String content,
            Instant createdAt
    ) {
        this(publicId, type, callId, toolName, success, null, content, createdAt);
    }
}
