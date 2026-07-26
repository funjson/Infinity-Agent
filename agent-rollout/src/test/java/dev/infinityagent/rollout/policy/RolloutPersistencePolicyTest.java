package dev.infinityagent.rollout.policy;

import dev.infinityagent.rollout.model.RollbackMarkerPayload;
import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutPayload;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 canonical Rollout 的真实持久化准入与专用回滚边界。
 */
class RolloutPersistencePolicyTest {

    /** 验证第一版策略在持久化前拒绝未知 envelope schema。 */
    @Test
    void rejectsUnknownEnvelopeSchema() {
        RolloutPersistencePolicy policy = RolloutPersistencePolicy.strictVersionOne();

        assertThrows(IllegalArgumentException.class, () -> policy.validate(draft(
                RolloutRecordType.EVENT_MESSAGE,
                2,
                StableRolloutPayload.of("event.test", 1, "payload")
        )));
    }

    /** 验证策略允许列表在进入基础设施适配器前拒绝未授权记录类型。 */
    @Test
    void rejectsRecordTypeOutsideAllowList() {
        RolloutRecordDraft draft = draft(
                RolloutRecordType.RESPONSE_ITEM,
                1,
                StableRolloutPayload.of("response.test", 1, "payload")
        );
        RolloutPersistencePolicy policy = new RolloutPersistencePolicy(
                Set.of(1),
                Set.of(RolloutRecordType.EVENT_MESSAGE),
                1_024
        );

        assertThrows(IllegalArgumentException.class, () -> policy.validate(draft));
    }

    /** 验证载荷预算按 UTF-8 canonical bytes 计算，而不是按 Java 字符数计算。 */
    @Test
    void rejectsCanonicalPayloadOverUtf8Budget() {
        RolloutRecordDraft draft = draft(
                RolloutRecordType.EVENT_MESSAGE,
                1,
                StableRolloutPayload.of("event.test", 1, "中文载荷")
        );
        int payloadBytes = draft.payload().canonicalForm().getBytes(StandardCharsets.UTF_8).length;
        RolloutPersistencePolicy policy = new RolloutPersistencePolicy(
                Set.of(1),
                Set.of(RolloutRecordType.EVENT_MESSAGE),
                payloadBytes - 1
        );

        assertThrows(IllegalArgumentException.class, () -> policy.validate(draft));
    }

    /** 验证普通入口拒绝 marker，而专用入口只接收单条 marker。 */
    @Test
    void separatesOrdinaryAndRollbackAppendAdmission() {
        UUID threadId = UUID.randomUUID();
        RolloutPersistencePolicy policy = RolloutPersistencePolicy.strictVersionOne();
        RolloutAppendBatch markerBatch = new RolloutAppendBatch(
                threadId,
                1,
                List.of(draft(
                        RolloutRecordType.ROLLBACK_MARKER,
                        1,
                        new RollbackMarkerPayload(1, 0, 1, "USER_REQUEST")
                ))
        );
        RolloutAppendBatch ordinaryBatch = new RolloutAppendBatch(
                threadId,
                1,
                List.of(draft(
                        RolloutRecordType.EVENT_MESSAGE,
                        1,
                        StableRolloutPayload.of("event.test", 1, "payload")
                ))
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> policy.validateOrdinaryAppend(markerBatch)
        );
        assertDoesNotThrow(() -> policy.validateRollbackAppend(markerBatch));
        assertThrows(
                IllegalArgumentException.class,
                () -> policy.validateRollbackAppend(ordinaryBatch)
        );
    }

    /** 创建不携带 Task 级关联的会话事实草稿。 */
    private static RolloutRecordDraft draft(
            RolloutRecordType type,
            int schemaVersion,
            RolloutPayload payload
    ) {
        return new RolloutRecordDraft(
                UUID.randomUUID(),
                null,
                null,
                null,
                null,
                0,
                type,
                schemaVersion,
                payload,
                Instant.parse("2026-07-22T00:00:00Z")
        );
    }
}
