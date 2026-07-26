package dev.infinityagent.tools.execution.patch;

import dev.infinityagent.execution.patch.PatchFileMutation;

import java.util.List;
import java.util.Objects;

/**
 * 保存 Codex 风格 Patch 解析后的来源指纹和确定文件变化。
 */
public record ParsedPatch(String sourceSha256, List<PatchFileMutation> mutations) {
    /**
     * 校验来源指纹并复制变化列表。
     */
    public ParsedPatch {
        Objects.requireNonNull(sourceSha256, "sourceSha256 不能为空");
        Objects.requireNonNull(mutations, "mutations 不能为空");
        mutations = List.copyOf(mutations);
        if (mutations.isEmpty()) {
            throw new IllegalArgumentException("补丁至少需要一个文件变化");
        }
    }
}
