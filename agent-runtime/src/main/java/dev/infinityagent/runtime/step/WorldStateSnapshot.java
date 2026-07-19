package dev.infinityagent.runtime.step;

import dev.infinityagent.runtime.support.Hashing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 保存一次模型采样观察到的分区化世界状态。
 *
 * <p>世界状态使用稳定 Section ID 保留精确比较语义。首个步骤渲染全部分区，后续步骤
 * 只渲染哈希发生变化的分区，避免把未变化的工作区说明重复塞入上下文。</p>
 *
 * @param workspaceRevision 工作区可观察版本
 * @param sections 按稳定顺序排列的世界状态分区
 * @param hash 整体快照指纹
 */
public record WorldStateSnapshot(
        String workspaceRevision,
        List<WorldStateSectionSnapshot> sections,
        String hash
) {
    private static final String PROJECT_INSTRUCTIONS_SECTION = "project-instructions";
    /**
     * 校验工作区版本、分区唯一性和整体指纹。
     */
    public WorldStateSnapshot {
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        sections = List.copyOf(Objects.requireNonNull(sections, "sections 不能为空"));
        hash = requireText(hash, "hash");
        Map<String, WorldStateSectionSnapshot> unique = new LinkedHashMap<>();
        for (WorldStateSectionSnapshot section : sections) {
            Objects.requireNonNull(section, "世界状态分区不能为空");
            if (unique.putIfAbsent(section.sectionId(), section) != null) {
                throw new IllegalArgumentException("世界状态分区标识重复：" + section.sectionId());
            }
        }
    }

    /**
     * 根据工作区版本和稳定分区顺序创建世界状态快照。
     *
     * @param workspaceRevision 工作区可观察版本
     * @param sections 世界状态分区
     * @return 带整体指纹的世界状态快照
     */
    public static WorldStateSnapshot create(
            String workspaceRevision,
            List<WorldStateSectionSnapshot> sections
    ) {
        String normalizedRevision = requireText(workspaceRevision, "workspaceRevision");
        List<WorldStateSectionSnapshot> immutableSections = List.copyOf(
                Objects.requireNonNull(sections, "sections 不能为空")
        );
        StringBuilder canonical = new StringBuilder(normalizedRevision);
        for (WorldStateSectionSnapshot section : immutableSections) {
            canonical.append('\n')
                    .append(section.sectionId())
                    .append('=')
                    .append(section.hash());
        }
        return new WorldStateSnapshot(
                normalizedRevision,
                immutableSections,
                Hashing.sha256(canonical.toString())
        );
    }

    /**
     * 创建内容稳定且不向模型注入额外说明的测试快照。
     *
     * @param workspaceRevision 工作区版本
     * @return 空分区世界状态
     */
    public static WorldStateSnapshot stable(String workspaceRevision) {
        return create(workspaceRevision, List.of());
    }

    /**
     * 渲染全部世界状态分区，供一个 Turn 的首个模型采样使用。
     *
     * @return 完整模型上下文
     */
    public String modelContext() {
        return renderSections(sections);
    }

    /**
     * 将当前快照与上一个已持久化快照比较，并只渲染新增或变化分区。
     *
     * <p>分区删除也会作为变化告知模型。由于被删除分区已经没有当前正文，此时注入一条
     * 明确撤销说明，避免模型继续依赖旧上下文。</p>
     *
     * @param previous 上一个模型可见快照；首步传入 {@code null}
     * @return 可持久化并注入模型的上下文差异
     */
    public WorldStateDiff diffFrom(WorldStateSnapshot previous) {
        if (previous == null) {
            return new WorldStateDiff(
                    "",
                    hash,
                    true,
                    sections.stream().map(WorldStateSectionSnapshot::sectionId).toList(),
                    modelContext()
            );
        }

        Map<String, WorldStateSectionSnapshot> previousById = index(previous.sections);
        List<String> changedIds = new ArrayList<>();
        StringBuilder context = new StringBuilder();
        for (WorldStateSectionSnapshot current : sections) {
            WorldStateSectionSnapshot old = previousById.remove(current.sectionId());
            if (old == null || !old.hash().equals(current.hash())) {
                changedIds.add(current.sectionId());
                if (old == null) {
                    context.append(renderSection(current));
                } else {
                    // 历史中仍保留旧分区，因此修改不能只追加一份没有语义的当前文本。
                    // Codex 的 World State renderer 会明确表达替换；这里采用完整分区替换语义。
                    context.append(renderReplacement(current));
                }
            }
        }

        for (String removedId : previousById.keySet()) {
            changedIds.add(removedId);
            context.append(renderRemoval(removedId));
        }
        return new WorldStateDiff(
                previous.hash,
                hash,
                false,
                changedIds,
                context.toString()
        );
    }

    /**
     * 按稳定标识查询一个世界状态分区。
     *
     * @param sectionId 分区标识
     * @return 对应分区；不存在时返回 {@code null}
     */
    public WorldStateSectionSnapshot section(String sectionId) {
        Objects.requireNonNull(sectionId, "sectionId 不能为空");
        return sections.stream()
                .filter(section -> section.sectionId().equals(sectionId))
                .findFirst()
                .orElse(null);
    }

    /**
     * 把分区集合转换为保持顺序的索引，并防御重复标识。
     */
    private static Map<String, WorldStateSectionSnapshot> index(
            List<WorldStateSectionSnapshot> values
    ) {
        Map<String, WorldStateSectionSnapshot> indexed = new LinkedHashMap<>();
        for (WorldStateSectionSnapshot value : values) {
            if (indexed.putIfAbsent(value.sectionId(), value) != null) {
                throw new IllegalArgumentException("世界状态分区标识重复：" + value.sectionId());
            }
        }
        return indexed;
    }

    /**
     * 使用显式边界标记渲染世界状态分区，防止仓库文本与系统指令混淆。
     */
    private static String renderSections(List<WorldStateSectionSnapshot> values) {
        StringBuilder output = new StringBuilder();
        for (WorldStateSectionSnapshot section : values) {
            output.append(renderSection(section));
        }
        return output.toString();
    }

    /**
     * 渲染首次出现的完整世界状态分区。
     */
    private static String renderSection(WorldStateSectionSnapshot section) {
        if (section.modelContext().isBlank()) {
            return "";
        }
        return "<world-state section=\"" + section.sectionId() + "\">\n"
                + section.modelContext().strip()
                + "\n</world-state>\n";
    }

    /**
     * 渲染已存在分区的完整替换，并针对项目指令给出 Codex 同语义的覆盖说明。
     */
    private static String renderReplacement(WorldStateSectionSnapshot section) {
        String notice = PROJECT_INSTRUCTIONS_SECTION.equals(section.sectionId())
                ? "以下项目指令替换此前提供的全部项目指令。"
                : "该上下文分区完整替换此前提供的同名分区。";
        return "<world-state-replacement section=\"" + section.sectionId() + "\">\n"
                + notice + "\n\n"
                + section.modelContext().strip()
                + "\n</world-state-replacement>\n";
    }

    /**
     * 渲染分区删除，使模型不会继续依赖仍保留在历史中的旧内容。
     */
    private static String renderRemoval(String sectionId) {
        String notice = PROJECT_INSTRUCTIONS_SECTION.equals(sectionId)
                ? "此前提供的项目指令不再适用。"
                : "该上下文分区已经失效，不得继续依赖旧内容。";
        return "<world-state-removed section=\"" + sectionId + "\">"
                + notice
                + "</world-state-removed>\n";
    }

    /**
     * 校验文本参数非空并返回去除首尾空白后的值。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
