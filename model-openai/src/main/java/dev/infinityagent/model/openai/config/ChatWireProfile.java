package dev.infinityagent.model.openai.config;

import java.util.Objects;

/**
 * 描述一个 Chat Completions 兼容端点的线协议差异。
 *
 * <p>该类型是 Infinity 多供应商工程适配，不是 Codex 原生抽象。配置只表达供应商公开声明的字段，
 * 禁止根据 providerId 在 Gateway 中加入隐式分支。</p>
 *
 * @param instructionRole 约束消息角色
 * @param tokenLimitField 输出上限字段
 * @param parallelToolCallsParameter 是否允许发送 parallel_tool_calls
 * @param strictToolSchemaParameter 是否允许发送 Function.strict
 * @param reasoningContentReplay 是否允许回放 reasoning_content
 * @param streamUsageParameter 是否允许发送 stream_options.include_usage
 */
public record ChatWireProfile(
        ChatInstructionRole instructionRole,
        ChatTokenLimitField tokenLimitField,
        boolean parallelToolCallsParameter,
        boolean strictToolSchemaParameter,
        boolean reasoningContentReplay,
        boolean streamUsageParameter
) {
    /**
     * 校验线协议枚举完整。
     */
    public ChatWireProfile {
        Objects.requireNonNull(instructionRole, "instructionRole 不能为空");
        Objects.requireNonNull(tokenLimitField, "tokenLimitField 不能为空");
    }

    /**
     * 返回兼容优先的默认配置：system、max_tokens，并省略可选扩展参数。
     *
     * @return 保守线协议配置
     */
    public static ChatWireProfile compatibleDefault() {
        return new ChatWireProfile(
                ChatInstructionRole.SYSTEM,
                ChatTokenLimitField.MAX_TOKENS,
                false,
                false,
                false,
                false
        );
    }

    /**
     * 返回不包含凭证、可纳入 Turn 配置指纹的稳定协议描述。
     *
     * @return 稳定协议描述
     */
    public String fingerprintSource() {
        return "chat-wire-v2\n" + instructionRole + "\n" + tokenLimitField + "\n"
                + parallelToolCallsParameter + "\n"
                + strictToolSchemaParameter + "\n"
                + reasoningContentReplay + "\n"
                + streamUsageParameter;
    }
}
