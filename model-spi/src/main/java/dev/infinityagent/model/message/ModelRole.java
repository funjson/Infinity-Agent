package dev.infinityagent.model.message;

/**
 * 定义统一模型消息中的参与角色。
 */
public enum ModelRole {
    /** Runtime 或项目提供的高优先级开发者指令。 */ DEVELOPER,
    /** 用户输入。 */ USER,
    /** 模型文本或工具调用。 */ ASSISTANT,
    /** 工具执行结果。 */ TOOL
}
