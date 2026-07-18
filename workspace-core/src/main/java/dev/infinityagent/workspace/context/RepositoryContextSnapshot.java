
package dev.infinityagent.workspace.context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 保存一次模型采样前捕获的完整仓库上下文快照。
 *
 * @param workspaceRevision 工作区可观察版本
 * @param sections 按稳定顺序排列的上下文分区
 * @param hash 快照整体指纹
 * @param truncated 是否因总上下文预算而截断
 */
public record RepositoryContextSnapshot(
        String workspaceRevision,
        List<RepositoryContextSection> sections,
        String hash,
        boolean truncated
) {
    /**
     * 校验工作区版本、分区唯一性和快照指纹。
     */
    public RepositoryContextSnapshot {
        workspaceRevision = requireText(workspaceRevision, "workspaceRevision");
        sections = List.copyOf(Objects.requireNonNull(sections, "sections 不能为空"));
        hash = requireText(hash, "hash");
        Map<String, RepositoryContextSection> unique = new LinkedHashMap<>();
        for (RepositoryContextSection section : sections) {
            Objects.requireNonNull(section, "上下文分区不能为空");
            if (unique.putIfAbsent(section.sectionId(), section) != null) {
                throw new IllegalArgumentException("上下文分区标识重复：" + section.sectionId());
            }
        }
    }

    /**
     * 根据工作区版本和有序分区创建带整体指纹的快照。
     *
     * @param workspaceRevision 工作区版本
     * @param sections 上下文分区
     * @param truncated 是否发生总预算截断
     * @return 仓库上下文快照
     */
    public static RepositoryContextSnapshot create(
            String workspaceRevision,
            List<RepositoryContextSection> sections,
            boolean truncated
    ) {
        String revision = requireText(workspaceRevision, "workspaceRevision");
        List<RepositoryContextSection> immutable = List.copyOf(sections);
        StringBuilder canonical = new StringBuilder(revision);
        for (RepositoryContextSection section : immutable) {
            canonical.append('\n').append(section.sectionId()).append('=').append(section.hash());
        }
        return new RepositoryContextSnapshot(
                revision,
                immutable,
                WorkspaceHashing.sha256(canonical.toString()),
                truncated
        );
    }

    /**
     * 与旧快照比较并生成按分区顺序排列的可解释差异。
     *
     * @param previous 旧快照；首次捕获时可以为空
     * @param maximumEntries 最大差异条目数
     * @return 仓库上下文差异
     */
    public RepositoryContextDiff diffFrom(
            RepositoryContextSnapshot previous,
            int maximumEntries
    ) {
        if (maximumEntries < 1) {
            throw new IllegalArgumentException("maximumEntries 必须大于零");
        }
        if (previous == null) {
            List<ContextChange> initial = sections.stream()
                    .limit(maximumEntries)
                    .map(section -> new ContextChange(
                            section.sectionId(),
                            ContextChangeKind.ADDED,
                            "",
                            section.hash()
                    ))
                    .toList();
            return new RepositoryContextDiff(
                    "",
                    workspaceRevision,
                    initial,
                    sections.size() > maximumEntries
            );
        }
        Map<String, RepositoryContextSection> oldById = new LinkedHashMap<>();
        previous.sections.forEach(section -> oldById.put(section.sectionId(), section));
        List<ContextChange> changes = new ArrayList<>();
        boolean truncatedDiff = false;
        for (RepositoryContextSection current : sections) {
            RepositoryContextSection old = oldById.remove(current.sectionId());
            if (old == null) {
                truncatedDiff = !append(changes, maximumEntries, new ContextChange(
                        current.sectionId(), ContextChangeKind.ADDED, "", current.hash()
                )) || truncatedDiff;
            } else if (!old.hash().equals(current.hash())) {
                truncatedDiff = !append(changes, maximumEntries, new ContextChange(
                        current.sectionId(), ContextChangeKind.MODIFIED, old.hash(), current.hash()
                )) || truncatedDiff;
            }
        }
        for (RepositoryContextSection removed : oldById.values()) {
            truncatedDiff = !append(changes, maximumEntries, new ContextChange(
                    removed.sectionId(), ContextChangeKind.REMOVED, removed.hash(), ""
            )) || truncatedDiff;
        }
        return new RepositoryContextDiff(
                previous.workspaceRevision,
                workspaceRevision,
                changes,
                truncatedDiff
        );
    }

    /**
     * 在未达到预算时追加差异条目。
     */
    private static boolean append(
            List<ContextChange> changes,
            int maximumEntries,
            ContextChange change
    ) {
        if (changes.size() >= maximumEntries) {
            return false;
        }
        changes.add(change);
        return true;
    }

    /**
     * 校验文本参数非空并返回规范化结果。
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
