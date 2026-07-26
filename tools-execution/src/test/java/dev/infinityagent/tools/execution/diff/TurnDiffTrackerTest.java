package dev.infinityagent.tools.execution.diff;

import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.execution.patch.AppliedPatchDelta;
import dev.infinityagent.execution.patch.PatchChangeKind;
import dev.infinityagent.execution.patch.PatchFileMutation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 TurnDiffTracker 的净变化、移动合并、失效和任务隔离语义。
 */
class TurnDiffTrackerTest {

    /**
     * 同一路径连续更新时应保留第一次旧内容和最后一次新内容。
     */
    @Test
    void shouldAggregateMultipleUpdatesIntoOneNetDiff() {
        TurnDiffTracker tracker = new TurnDiffTracker();
        ExecutionIdentity identity = identity();

        tracker.track(identity, delta(update("src/App.java", "one\n", "two\n"), true));
        tracker.track(identity, delta(update("src/App.java", "two\n", "three\n"), true));

        TurnDiffSnapshot snapshot = tracker.query(identity.taskId(), identity.turnId());
        assertEquals(TurnDiffState.EXACT, snapshot.state());
        assertEquals(2, snapshot.appliedDeltaCount());
        assertTrue(snapshot.unifiedDiff().contains("-one"));
        assertTrue(snapshot.unifiedDiff().contains("+three"));
        assertFalse(snapshot.unifiedDiff().contains("-two"));
    }

    /**
     * 本轮新增后又删除的文件没有净变化，最终状态应回到 EMPTY。
     */
    @Test
    void shouldRemoveAddThenDeleteFromNetDiff() {
        TurnDiffTracker tracker = new TurnDiffTracker();
        ExecutionIdentity identity = identity();
        PatchFileMutation add = new PatchFileMutation(
                PatchChangeKind.ADD,
                "notes.txt",
                null,
                null,
                "",
                "temporary\n"
        );
        PatchFileMutation delete = new PatchFileMutation(
                PatchChangeKind.DELETE,
                "notes.txt",
                null,
                "sha256-placeholder",
                "temporary\n",
                ""
        );

        tracker.track(identity, delta(add, true));
        tracker.track(identity, delta(delete, true));

        TurnDiffSnapshot snapshot = tracker.query(identity.taskId(), identity.turnId());
        assertEquals(TurnDiffState.EMPTY, snapshot.state());
        assertEquals("", snapshot.unifiedDiff());
    }

    /**
     * 连续移动应只展示最初路径到最终路径，而不是暴露中间临时路径。
     */
    @Test
    void shouldKeepOriginalPathAcrossMoveChain() {
        TurnDiffTracker tracker = new TurnDiffTracker();
        ExecutionIdentity identity = identity();
        PatchFileMutation firstMove = move("a.txt", "b.txt", "old\n", "middle\n");
        PatchFileMutation secondMove = move("b.txt", "c.txt", "middle\n", "final\n");

        tracker.track(identity, delta(firstMove, true));
        tracker.track(identity, delta(secondMove, true));

        String diff = tracker.query(identity.taskId(), identity.turnId()).unifiedDiff();
        assertTrue(diff.contains("diff --git a/a.txt b/c.txt"));
        assertFalse(diff.contains("a/b.txt b/c.txt"));
    }

    /**
     * 非精确 Delta 必须永久清除旧差异，之后的精确 Delta 也不能自行恢复可信状态。
     */
    @Test
    void shouldStayInvalidatedAfterInexactDelta() {
        TurnDiffTracker tracker = new TurnDiffTracker();
        ExecutionIdentity identity = identity();
        tracker.track(identity, delta(update("a.txt", "old\n", "new\n"), true));

        tracker.track(identity, delta(update("a.txt", "new\n", "unknown\n"), false));
        tracker.track(identity, delta(update("a.txt", "unknown\n", "later\n"), true));

        TurnDiffSnapshot snapshot = tracker.query(identity.taskId(), identity.turnId());
        assertEquals(TurnDiffState.INVALIDATED, snapshot.state());
        assertEquals(TurnDiffInvalidationReason.INEXACT_PATCH_DELTA, snapshot.invalidationReason());
        assertEquals("", snapshot.unifiedDiff());
    }

    /**
     * 相同 Turn 标识下的不同 Task 也必须拥有隔离的聚合状态。
     */
    @Test
    void shouldIsolateTasksSharingTurnId() {
        TurnDiffTracker tracker = new TurnDiffTracker();
        UUID turnId = UUID.randomUUID();
        ExecutionIdentity first = identity(UUID.randomUUID(), turnId);
        ExecutionIdentity second = identity(UUID.randomUUID(), turnId);

        tracker.track(first, delta(update("first.txt", "a\n", "b\n"), true));

        assertEquals(TurnDiffState.EXACT, tracker.query(first.taskId(), turnId).state());
        assertEquals(TurnDiffState.EMPTY, tracker.query(second.taskId(), turnId).state());
    }

    /**
     * 创建更新变化。
     */
    private static PatchFileMutation update(String path, String oldContent, String newContent) {
        return new PatchFileMutation(
                PatchChangeKind.UPDATE,
                path,
                null,
                "sha256-placeholder",
                oldContent,
                newContent
        );
    }

    /**
     * 创建移动变化。
     */
    private static PatchFileMutation move(
            String source,
            String destination,
            String oldContent,
            String newContent
    ) {
        return new PatchFileMutation(
                PatchChangeKind.MOVE,
                source,
                destination,
                "sha256-placeholder",
                oldContent,
                newContent
        );
    }

    /**
     * 创建单变化 Delta。
     */
    private static AppliedPatchDelta delta(PatchFileMutation mutation, boolean exact) {
        return new AppliedPatchDelta(List.of(mutation), exact);
    }

    /**
     * 创建随机执行身份。
     */
    private static ExecutionIdentity identity() {
        return identity(UUID.randomUUID(), UUID.randomUUID());
    }

    /**
     * 使用指定 Task 和 Turn 创建执行身份。
     */
    private static ExecutionIdentity identity(UUID taskId, UUID turnId) {
        return new ExecutionIdentity(
                UUID.randomUUID().toString(),
                UUID.randomUUID(),
                turnId,
                taskId,
                UUID.randomUUID(),
                "call-1",
                1
        );
    }
}
