package dev.infinityagent.skills.service;

import dev.infinityagent.skills.model.SkillMetadata;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 保存 Skill 元数据目录并按需读取完整说明。
 */
public final class SkillCatalog {
    private final Map<String, SkillMetadata> skills;
    private final int maximumContentBytes;

    /** 创建不可变 Skill 目录。 */
    public SkillCatalog(List<SkillMetadata> skills, int maximumContentBytes) {
        LinkedHashMap<String, SkillMetadata> byName = new LinkedHashMap<>();
        for (SkillMetadata skill : skills) {
            byName.put(skill.name(), skill);
        }
        this.skills = Map.copyOf(byName);
        if (maximumContentBytes < 1_024) {
            throw new IllegalArgumentException("maximumContentBytes 不能小于 1024");
        }
        this.maximumContentBytes = maximumContentBytes;
    }

    /** 返回稳定排序的模型可见元数据。 */
    public List<SkillMetadata> list() {
        return skills.values().stream()
                .sorted(java.util.Comparator.comparing(SkillMetadata::name))
                .toList();
    }

    /** 按名称读取完整 SKILL.md，并重新校验文件没有变成符号链接。 */
    public Optional<String> read(String name) {
        SkillMetadata metadata = skills.get(Objects.requireNonNull(name, "name 不能为空"));
        if (metadata == null) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(metadata.skillFile(), LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(metadata.skillFile())) {
            throw new IllegalStateException("Skill 文件已经失效或变成符号链接");
        }
        try (InputStream input = Files.newInputStream(metadata.skillFile())) {
            byte[] bytes = input.readNBytes(maximumContentBytes + 1);
            if (bytes.length > maximumContentBytes) {
                throw new IllegalArgumentException("SKILL.md 超出内容预算");
            }
            return Optional.of(decodeUtf8(bytes));
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取 SKILL.md", failure);
        }
    }

    /** 严格解码完整 Skill 正文，拒绝把损坏字节作为替换字符交给模型。 */
    private static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException("SKILL.md 不是合法 UTF-8", failure);
        }
    }
}
