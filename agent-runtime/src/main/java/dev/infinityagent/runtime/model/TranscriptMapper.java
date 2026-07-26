package dev.infinityagent.runtime.model;

import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.model.message.AssistantTextMessage;
import dev.infinityagent.model.message.AssistantToolCallMessage;
import dev.infinityagent.model.message.DeveloperModelMessage;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.ToolResultMessage;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.message.ProviderStateMessage;
import dev.infinityagent.model.protocol.ModelProtocol;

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
            // Codex 将 AGENTS、World State 和 Turn Aborted 等运行时片段作为 contextual user
            // 交给模型，而不是提升为 Developer 指令。Provider 层只需要看到用户角色。
            case CONTEXT, INTERNAL_CONTEXT -> new UserModelMessage(entry.content());
            case USER -> new UserModelMessage(entry.content());
            case ASSISTANT_TEXT -> new AssistantTextMessage(entry.content());
            case ASSISTANT_TOOL_CALL -> new AssistantToolCallMessage(
                    entry.callId(),
                    entry.toolName(),
                    entry.content()
            );
            case PROVIDER_STATE -> {
                dev.infinityagent.domain.transcript.ProviderStateRef state = entry.providerState();
                yield new ProviderStateMessage(
                        state.providerId(),
                        ModelProtocol.valueOf(state.providerProtocol()),
                        state.stateType(),
                        entry.content(),
                        state.replayable()
                );
            }
            case TOOL_RESULT -> new ToolResultMessage(
                    entry.callId(),
                    entry.toolName(),
                    Boolean.TRUE.equals(entry.success()),
                    entry.content()
            );
        };
    }
}
