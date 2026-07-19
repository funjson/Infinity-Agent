package dev.infinityagent.runtime.model;

import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.model.message.DeveloperModelMessage;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.UserModelMessage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * 验证持久化 Transcript 到模型协议消息的权限角色映射。
 */
class TranscriptMapperTest {

    /**
     * Runtime 世界状态属于上下文型用户片段，不能被提升为开发者指令。
     */
    @Test
    void 上下文条目映射为用户角色() {
        ModelMessage message = TranscriptMapper.toModelMessages(List.of(entry(
                TranscriptEntryType.CONTEXT,
                "<world-state>context</world-state>"
        ))).getFirst();

        assertInstanceOf(UserModelMessage.class, message);
    }

    /**
     * 真正的开发者约束仍然保留开发者角色。
     */
    @Test
    void 开发者条目保持开发者角色() {
        ModelMessage message = TranscriptMapper.toModelMessages(List.of(entry(
                TranscriptEntryType.DEVELOPER,
                "developer rule"
        ))).getFirst();

        assertInstanceOf(DeveloperModelMessage.class, message);
    }

    /**
     * 创建只包含角色映射所需字段的测试 Transcript 条目。
     */
    private static TranscriptEntry entry(TranscriptEntryType type, String content) {
        return new TranscriptEntry(
                1,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                type,
                null,
                null,
                null,
                content,
                Instant.parse("2026-07-18T00:00:00Z")
        );
    }
}
