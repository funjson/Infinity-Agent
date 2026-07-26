package dev.infinityagent.skills.tool;

/**
 * 隔离 read_skill JSON 参数协议。
 */
public interface SkillToolCodec {
    /** 严格解析 Skill 名称。 */
    String decodeName(String argumentsJson);
}
