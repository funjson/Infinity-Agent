package dev.infinityagent.rollout.replay;

import dev.infinityagent.rollout.model.RollbackMarkerPayload;
import dev.infinityagent.rollout.model.RolloutRecord;
import dev.infinityagent.rollout.model.RolloutRecordType;
import dev.infinityagent.rollout.model.StableRolloutPayload;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证严格 sequence、未知版本、回滚修订和检查点 tail 的纯 Replay 语义。
 */
class RolloutReplayerTest {

    /** 验证回滚只裁剪可见投影，并保留完整审计记录。 */
    @Test
    void rollbackCreatesNewHistoryRevisionWithoutDeletingAudit() {
        UUID threadId = UUID.randomUUID();
        UUID firstTurn = UUID.randomUUID();
        UUID secondTurn = UUID.randomUUID();
        List<RolloutRecord> records = List.of(
                record(threadId, 1, RolloutRecordType.SESSION_META, payload("session"), 1),
                turnRecord(threadId, firstTurn, 2, "transcript.user", "question-1"),
                turnRecord(threadId, firstTurn, 3, "transcript.assistant", "answer-1"),
                turnRecord(threadId, secondTurn, 4, "transcript.user", "question-2"),
                turnRecord(threadId, secondTurn, 5, "transcript.assistant", "answer-2"),
                new RolloutRecord(
                        6, UUID.randomUUID(), threadId, null, null, null, null, 0,
                        RolloutRecordType.ROLLBACK_MARKER, 1,
                        new RollbackMarkerPayload(1, 0, 1, "USER_REQUEST"),
                        Instant.parse("2026-01-01T00:00:06Z")
                ),
                turnRecord(threadId, firstTurn, 7, "transcript.assistant", "answer-after-rollback")
        );

        ReplayState state = RolloutReplayer.strictVersionOne().replay(threadId, records);

        assertEquals(List.of(1L, 2L, 3L, 7L), state.visibleRecords().stream()
                .map(RolloutRecord::threadSequence)
                .toList());
        assertEquals(7, state.auditRecords().size());
        assertEquals(1, state.historyRevision());
    }

    /** 创建携带稳定 Turn 边界的测试记录。 */
    private static RolloutRecord turnRecord(
            UUID threadId,
            UUID turnId,
            long sequence,
            String payloadType,
            String content
    ) {
        return new RolloutRecord(
                sequence,
                UUID.randomUUID(),
                threadId,
                turnId,
                null,
                null,
                null,
                0,
                RolloutRecordType.RESPONSE_ITEM,
                1,
                StableRolloutPayload.of(payloadType, 1, content),
                Instant.parse("2026-01-01T00:00:00Z").plusSeconds(sequence)
        );
    }

    /** 验证 sequence 缺口不会被静默跳过。 */
    @Test
    void sequenceGapFailsClosed() {
        UUID threadId = UUID.randomUUID();
        List<RolloutRecord> records = List.of(
                record(threadId, 1, RolloutRecordType.SESSION_META, payload("session"), 1),
                record(threadId, 3, RolloutRecordType.RESPONSE_ITEM, payload("gap"), 1)
        );

        assertThrows(
                RolloutReplayException.class,
                () -> RolloutReplayer.strictVersionOne().replay(threadId, records)
        );
    }

    /** 验证未知 envelope 版本必须失败关闭。 */
    @Test
    void unknownSchemaFailsClosed() {
        UUID threadId = UUID.randomUUID();
        RolloutRecord unknown = record(
                threadId,
                1,
                RolloutRecordType.SESSION_META,
                payload("session"),
                2
        );

        assertThrows(
                UnsupportedRolloutSchemaException.class,
                () -> RolloutReplayer.strictVersionOne().replay(threadId, List.of(unknown))
        );
    }

    /** 验证从空历史与检查点加 tail 重放得到相同投影摘要。 */
    @Test
    void checkpointAndTailMatchesFullReplay() {
        UUID threadId = UUID.randomUUID();
        RolloutRecord first = record(
                threadId, 1, RolloutRecordType.SESSION_META, payload("session"), 1
        );
        RolloutRecord second = record(
                threadId, 2, RolloutRecordType.RESPONSE_ITEM, payload("answer"), 1
        );
        RolloutReplayer replayer = RolloutReplayer.strictVersionOne();
        ReplayState prefix = replayer.replay(threadId, List.of(first));
        ReplayCheckpoint checkpoint = ReplayCheckpoint.fromState(
                prefix,
                Instant.parse("2026-01-01T00:01:00Z")
        );

        ReplayState fromCheckpoint = replayer.replay(
                threadId,
                List.of(second),
                Optional.of(checkpoint)
        );
        ReplayState full = replayer.replay(threadId, List.of(first, second));

        assertEquals(full.projectionHash(), fromCheckpoint.projectionHash());
    }

    /** 创建普通稳定文本载荷。 */
    private static StableRolloutPayload payload(String content) {
        return StableRolloutPayload.of("test.payload", 1, content);
    }

    /** 创建不携带 Task 关联的会话级测试记录。 */
    private static RolloutRecord record(
            UUID threadId,
            long sequence,
            RolloutRecordType type,
            StableRolloutPayload payload,
            int schemaVersion
    ) {
        return new RolloutRecord(
                sequence,
                UUID.randomUUID(),
                threadId,
                null,
                null,
                null,
                null,
                0,
                type,
                schemaVersion,
                payload,
                Instant.parse("2026-01-01T00:00:00Z").plusSeconds(sequence)
        );
    }
}
