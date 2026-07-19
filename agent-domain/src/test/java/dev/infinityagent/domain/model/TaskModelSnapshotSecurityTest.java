package dev.infinityagent.domain.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 验证任务模型快照的基础指令参与执行契约，但不会进入普通文本摘要。
 */
final class TaskModelSnapshotSecurityTest {

    /**
     * 基础指令变化必须改变指纹源，同时指纹源和安全摘要都不得包含指令正文。
     */
    @Test
    void hashesBaseInstructionsWithoutLeakingPlaintext() {
        String sensitiveInstructions = "仅用于测试的敏感基础指令";
        TaskModelSnapshot first = snapshot(sensitiveInstructions);
        TaskModelSnapshot second = snapshot("另一套可信基础指令");

        assertFalse(first.fingerprintSource().contains(sensitiveInstructions));
        assertFalse(first.toString().contains(sensitiveInstructions));
        assertNotEquals(first.fingerprintSource(), second.fingerprintSource());
    }

    /**
     * 创建只改变基础指令正文的测试快照。
     *
     * @param baseInstructions 基础指令正文
     * @return 测试快照
     */
    private static TaskModelSnapshot snapshot(String baseInstructions) {
        return new TaskModelSnapshot(
                new ModelRef("test-provider", "test-model"),
                "OPENAI_RESPONSES",
                baseInstructions,
                true,
                false,
                false,
                false,
                "responses-v1",
                "route-v1"
        );
    }
}
