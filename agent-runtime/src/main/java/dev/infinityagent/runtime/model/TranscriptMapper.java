package dev.infinityagent.runtime.model;

import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.model.message.AssistantTextMessage;
import dev.infinityagent.model.message.AssistantToolCallMessage;
import dev.infinityagent.model.message.DeveloperModelMessage;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;

import java.util.List;

/**
 * 把持久化 Transcript 转换成 Provider 无关的模型输入消息。
 */
public final class TranscriptMapper {
    /**
     * 禁止实例化只提供静态转换能力的会话记录映射器。
     */
    private TranscriptMapper() {
    }
    /**
     * 把当前对象转换成另一层使用的稳定表示。
     */
    public static List<ModelMessage> toModelMessages(List<TranscriptEntry> entries) {
        return entries.stream().map(TranscriptMapper::toModelMessage).toList();
    }

    /**
     * 把一条持久化会话记录转换为对应的供应商无关模型消息。
     */
    private static ModelMessage toModelMessage(TranscriptEntry entry) {
        return switch (entry.type()) {
            case DEVELOPER -> new DeveloperModelMessage(entry.content());
            case USER -> new UserModelMessage(entry.content());
            case ASSISTANT_TEXT -> new AssistantTextMessage(entry.content());
            case ASSISTANT_TOOL_CALL -> new AssistantToolCallMessage(
                    entry.callId(),
                    entry.toolName(),
                    entry.content()
            );
            case TOOL_RESULT -> new ToolResultMessage(
                    entry.callId(),
                    entry.toolName(),
                    Boolean.TRUE.equals(entry.success()),
                    entry.content()
            );
        };
    }
}
