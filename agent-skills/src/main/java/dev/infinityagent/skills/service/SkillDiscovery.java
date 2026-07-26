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
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 从配置根目录发现具有合法 front matter 的 SKILL.md。
 */
public final class SkillDiscovery {
    private static final int METADATA_READ_LIMIT = 16_384;

    /**
     * 按根目录顺序发现 Skill；同名 Skill 由后出现的更高优先级根覆盖。
     */
    public List<SkillMetadata> discover(List<Path> roots) {
        Map<String, SkillMetadata> byName = new LinkedHashMap<>();
        for (int rootIndex = 0; rootIndex < roots.size(); rootIndex++) {
            Path root = roots.get(rootIndex).toAbsolutePath().normalize();
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(root)) {
                continue;
            }
            try (var children = Files.list(root)) {
                List<Path> directories = children
                        .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                        .filter(path -> !Files.isSymbolicLink(path))
                        .sorted()
                        .toList();
                for (Path directory : directories) {
                    Path skillFile = directory.resolve("SKILL.md").normalize();
                    if (!skillFile.startsWith(root)
                            || !Files.isRegularFile(skillFile, LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(skillFile)) {
                        continue;
                    }
                    SkillMetadata metadata = parse(
                            skillFile,
                            "root-" + rootIndex + "/" + directory.getFileName()
                    );
                    byName.put(metadata.name(), metadata);
                }
            } catch (IOException failure) {
                throw new IllegalStateException("无法扫描 Skill 根目录", failure);
            }
        }
        return List.copyOf(byName.values());
    }

    /** 读取受预算保护的 YAML front matter。 */
    private static SkillMetadata parse(Path skillFile, String source) {
        try (InputStream input = Files.newInputStream(skillFile)) {
            // 元数据发现不能为了读取几行 front matter 把任意大的 Skill 正文载入内存。
            byte[] bytes = input.readNBytes(METADATA_READ_LIMIT + 1);
            if (bytes.length < 3 || bytes[0] != '-' || bytes[1] != '-' || bytes[2] != '-') {
                throw new IllegalArgumentException("SKILL.md 缺少 YAML front matter");
            }
            int end = findFrontMatterEnd(bytes);
            if (end < 0) {
                throw new IllegalArgumentException("SKILL.md front matter 未闭合");
            }
            // 只解码闭合的 front matter，避免预算边界恰好切在正文多字节字符中时误报。
            String prefix = decodeUtf8(bytes, end + 4);
            String name = null;
            String description = null;
            for (String line : prefix.substring(3, end).lines().toList()) {
                int separator = line.indexOf(':');
                if (separator < 0) {
                    continue;
                }
                String key = line.substring(0, separator).strip();
                String value = unquote(line.substring(separator + 1).strip());
                if ("name".equals(key)) {
                    name = value;
                } else if ("description".equals(key)) {
                    description = value;
                }
            }
            return new SkillMetadata(name, description, source, skillFile);
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取 Skill 元数据", failure);
        }
    }

    /** 在元数据预算内查找换行后的 YAML 结束标记。 */
    private static int findFrontMatterEnd(byte[] bytes) {
        int limit = Math.min(bytes.length - 4, METADATA_READ_LIMIT - 4);
        for (int index = 3; index <= limit; index++) {
            if (bytes[index] == '\n'
                    && bytes[index + 1] == '-'
                    && bytes[index + 2] == '-'
                    && bytes[index + 3] == '-') {
                return index;
            }
        }
        return -1;
    }

    /** 严格解码 UTF-8，拒绝用替换字符悄悄改变 Skill 元数据。 */
    private static String decodeUtf8(byte[] bytes, int length) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, length))
                    .toString();
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException("SKILL.md 元数据不是合法 UTF-8", failure);
        }
    }

    /** 去除简单单行 YAML 引号。 */
    private static String unquote(String value) {
        Objects.requireNonNull(value, "value 不能为空");
        if (value.length() >= 2
                && (value.startsWith("\"") && value.endsWith("\"")
                || value.startsWith("'") && value.endsWith("'"))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
