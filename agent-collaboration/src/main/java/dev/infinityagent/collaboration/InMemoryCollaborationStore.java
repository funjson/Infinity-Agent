package dev.infinityagent.collaboration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 提供确定性测试和单进程嵌入部署使用的线程安全协作存储。
 */
public final class InMemoryCollaborationStore implements CollaborationStore {
    private final Map<UUID, SubagentNode> nodes = new HashMap<>();
    private final Map<UUID, Set<UUID>> executionOwners = new HashMap<>();
    private final List<MailboxEntry> mailbox = new ArrayList<>();

    /**
     * 原子校验根树容量、深度和规范路径唯一性后预留节点。
     */
    @Override
    public synchronized boolean reserve(
            SubagentNode node,
            int maximumAgents,
            int maximumDepth
    ) {
        if (maximumAgents < 1 || maximumDepth < 1) {
            throw new IllegalArgumentException("子代理容量限制必须为正数");
        }
        long existing = nodes.values().stream()
                .filter(value -> value.rootThreadId().equals(node.rootThreadId()))
                .count();
        boolean duplicatePath = nodes.values().stream().anyMatch(value ->
                value.rootThreadId().equals(node.rootThreadId())
                        && value.canonicalPath().equals(node.canonicalPath())
        );
        if (existing >= maximumAgents
                || node.depth() > maximumDepth
                || duplicatePath
                || nodes.containsKey(node.threadId())) {
            return false;
        }
        nodes.put(node.threadId(), node);
        return true;
    }

    /**
     * 按 Thread 标识查询节点。
     */
    @Override
    public synchronized Optional<SubagentNode> find(UUID threadId) {
        return Optional.ofNullable(nodes.get(threadId));
    }

    /**
     * 返回全部节点的稳定快照，供嵌入式控制面模拟启动恢复。
     */
    @Override
    public synchronized List<SubagentNode> listAll() {
        return nodes.values().stream()
                .sorted(Comparator.comparing(SubagentNode::createdAt)
                        .thenComparing(SubagentNode::canonicalPath))
                .toList();
    }

    /**
     * 依次尝试 UUID 和规范路径解析目标。
     */
    @Override
    public synchronized Optional<SubagentNode> resolve(UUID rootThreadId, String target) {
        try {
            SubagentNode byId = nodes.get(UUID.fromString(target));
            if (byId != null && byId.rootThreadId().equals(rootThreadId)) {
                return Optional.of(byId);
            }
        } catch (IllegalArgumentException ignored) {
            // 目标不是 UUID 时继续按规范任务路径解析，不能把正常路径输入记录成异常。
        }
        return nodes.values().stream()
                .filter(node -> node.rootThreadId().equals(rootThreadId))
                .filter(node -> node.canonicalPath().equals(target))
                .findFirst();
    }

    /**
     * 返回按规范路径排序的根树快照。
     */
    @Override
    public synchronized List<SubagentNode> list(UUID rootThreadId, String pathPrefix) {
        String normalized = pathPrefix == null ? "" : pathPrefix.strip();
        return nodes.values().stream()
                .filter(node -> node.rootThreadId().equals(rootThreadId))
                .filter(node -> normalized.isEmpty() || node.canonicalPath().startsWith(normalized))
                .sorted(Comparator.comparing(SubagentNode::canonicalPath))
                .toList();
    }

    /**
     * 原子更新匹配源状态的节点。
     */
    @Override
    public synchronized boolean transition(
            UUID threadId,
            Set<SubagentStatus> expected,
            SubagentStatus target,
            java.time.Instant now
    ) {
        SubagentNode current = nodes.get(threadId);
        if (current == null || !expected.contains(current.status())) {
            return false;
        }
        nodes.put(threadId, current.withStatus(target, now));
        return true;
    }

    /**
     * 为根树申请有界执行许可。
     */
    @Override
    public synchronized boolean tryAcquireExecution(
            UUID rootThreadId,
            UUID threadId,
            int maximumConcurrent
    ) {
        if (maximumConcurrent < 1) {
            throw new IllegalArgumentException("子代理并发限制必须为正数");
        }
        Set<UUID> owners = executionOwners.computeIfAbsent(rootThreadId, ignored -> new HashSet<>());
        if (owners.contains(threadId)) {
            return true;
        }
        if (owners.size() >= maximumConcurrent) {
            return false;
        }
        owners.add(threadId);
        return true;
    }

    /**
     * 幂等释放根树执行许可。
     */
    @Override
    public synchronized void releaseExecution(UUID rootThreadId, UUID threadId) {
        Set<UUID> owners = executionOwners.get(rootThreadId);
        if (owners != null) {
            owners.remove(threadId);
        }
    }

    /**
     * 按目标 Mailbox 分配序号并使用公开标识去重。
     */
    @Override
    public synchronized MailboxEntry append(MailboxEntry entry) {
        Optional<MailboxEntry> duplicate = mailbox.stream()
                .filter(existing -> existing.publicId().equals(entry.publicId()))
                .findFirst();
        if (duplicate.isPresent()) {
            return duplicate.orElseThrow();
        }
        long sequence = mailbox.stream()
                .filter(existing -> existing.targetThreadId().equals(entry.targetThreadId()))
                .mapToLong(MailboxEntry::sequence)
                .max()
                .orElse(0L) + 1L;
        MailboxEntry persisted = new MailboxEntry(
                sequence,
                entry.publicId(),
                entry.rootThreadId(),
                entry.senderThreadId(),
                entry.targetThreadId(),
                entry.kind(),
                entry.content(),
                entry.createdAt()
        );
        mailbox.add(persisted);
        return persisted;
    }

    /**
     * 返回目标 Mailbox 游标之后的有序更新。
     */
    @Override
    public synchronized List<MailboxEntry> listAfter(UUID targetThreadId, long afterSequence) {
        return mailbox.stream()
                .filter(entry -> entry.targetThreadId().equals(targetThreadId))
                .filter(entry -> entry.sequence() > afterSequence)
                .sorted(Comparator.comparingLong(MailboxEntry::sequence))
                .toList();
    }
}
