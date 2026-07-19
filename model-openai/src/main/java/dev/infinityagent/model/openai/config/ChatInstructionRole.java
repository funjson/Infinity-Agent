package dev.infinityagent.model.openai.config;

/**
 * 定义 Chat Completions 兼容服务接收系统约束时使用的消息角色。
 */
public enum ChatInstructionRole {
    /** 使用兼容面最广的 system 角色。 */
    SYSTEM,
    /** 仅在供应商明确支持时使用 OpenAI developer 角色。 */
    DEVELOPER
}
