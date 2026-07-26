package dev.infinityagent.controlplane.memory;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.memory.model.MemoryCandidate;
import dev.infinityagent.memory.model.MemorySource;
import dev.infinityagent.memory.spi.MemorySourceReader;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.rollout.model.RolloutPage;
import dev.infinityagent.rollout.model.RolloutRecord;
import dev.infinityagent.rollout.store.RolloutStore;
import dev.infinityagent.runtime.store.AgentStateStore;

import java.util.Objects;

/**
 * 从 canonical Rollout 分页构造阶段一记忆来源。
 */
public final class CanonicalRolloutMemorySourceReader implements MemorySourceReader {
    private static final int PAGE_SIZE = 256;

    private final RolloutStore rolloutStore;
    private final AgentStateStore stateStore;
    private final MemorySecretRedactor redactor;
    private final int maximumCharacters;

    /** 创建 Rollout 记忆来源读取器。 */
    public CanonicalRolloutMemorySourceReader(
            RolloutStore rolloutStore,
            AgentStateStore stateStore,
            MemorySecretRedactor redactor,
            int maximumCharacters
    ) {
        this.rolloutStore = Objects.requireNonNull(rolloutStore, "rolloutStore 不能为空");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.redactor = Objects.requireNonNull(redactor, "redactor 不能为空");
        if (maximumCharacters < 1_024) {
            throw new IllegalArgumentException("maximumCharacters 不能小于 1024");
        }
        this.maximumCharacters = maximumCharacters;
    }

    /** 读取候选 Thread 的稳定 Rollout head，并把正文限制在显式预算内。 */
    @Override
    public MemorySource read(MemoryCandidate candidate) {
        AgentTask task = stateStore.findTask(candidate.taskId())
                .orElseThrow(() -> new IllegalStateException("记忆候选关联 Task 不存在"));
        if (!task.threadId().equals(candidate.threadId())) {
            throw new IllegalStateException("记忆候选与 Task 的 Thread 归属不一致");
        }
        long head = rolloutStore.headSequence(candidate.threadId());
        StringBuilder content = new StringBuilder();
        long cursor = 0;
        while (cursor < head && content.length() < maximumCharacters) {
            RolloutPage page = rolloutStore.readAfter(candidate.threadId(), cursor, PAGE_SIZE);
            for (RolloutRecord record : page.records()) {
                if (record.threadSequence() > head) {
                    break;
                }
                // Phase 1 对应“每个 Rollout/Task 独立提取”，不能把同一 Thread 后续
                // continuation 或用户 Turn 混进旧候选，否则会重复记忆并丢失来源边界。
                if (!candidate.taskId().equals(record.taskId())) {
                    continue;
                }
                appendRecord(content, record, maximumCharacters);
                if (content.length() >= maximumCharacters) {
                    break;
                }
            }
            if (page.records().isEmpty()) {
                break;
            }
            cursor = page.nextCursor();
        }
        return new MemorySource(
                candidate.threadId(),
                candidate.taskId(),
                head,
                redactor.redact(content.toString()),
                "rollout://" + candidate.threadId() + "/task/" + candidate.taskId()
                        + "?head=" + head,
                task.modelRef(),
                ModelInfo.fromTaskModelSnapshot(task.modelSnapshot())
        );
    }

    /** 使用类型和 sequence 边界渲染一条不可变 Rollout 事实，并严格服从总字符预算。 */
    private static void appendRecord(
            StringBuilder output,
            RolloutRecord record,
            int maximumCharacters
    ) {
        String rendered = "<rollout-record sequence=\"" + record.threadSequence()
                + "\" type=\"" + record.recordType().name() + "\">\n"
                + record.payload().canonicalForm()
                + "\n</rollout-record>\n";
        int remaining = maximumCharacters - output.length();
        if (rendered.length() <= remaining) {
            output.append(rendered);
            return;
        }
        String marker = "\n[Rollout 记录因记忆预算截断]";
        int payloadBudget = Math.max(0, remaining - marker.length());
        output.append(rendered, 0, Math.min(payloadBudget, rendered.length()));
        if (remaining >= marker.length()) {
            output.append(marker);
        }
    }
}
