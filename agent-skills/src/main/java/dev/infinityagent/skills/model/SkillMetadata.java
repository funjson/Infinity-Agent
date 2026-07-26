package dev.infinityagent.skills.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 保存渐进式 Skill 目录元数据和内部正文路径。
 *
 * @param name 稳定 Skill 名称
 * @param description 模型可见用途说明
 * @param source 模型可见来源标识
 * @param skillFile 仅宿主可见的 SKILL.md 规范路径
 */
public record SkillMetadata(
        String name,
        String description,
        String source,
        Path skillFile
) {
    /** 校验名称、说明、来源和路径。 */
    public SkillMetadata {
        name = requireText(name, "name");
        description = requireText(description, "description");
        source = requireText(source, "source");
        skillFile = Objects.requireNonNull(skillFile, "skillFile 不能为空")
                .toAbsolutePath()
                .normalize();
    }

    /** 校验普通文本字段。 */
    private static String requireText(String value, String field) {
        String normalized = Objects.requireNonNull(value, field + " 不能为空").strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
