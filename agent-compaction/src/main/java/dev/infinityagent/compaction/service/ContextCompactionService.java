package dev.infinityagent.compaction.service;

import dev.infinityagent.compaction.model.CompactionPolicy;
import dev.infinityagent.compaction.model.CompactionRecord;
import dev.infinityagent.compaction.model.CompactionRequest;
import dev.infinityagent.compaction.model.CompactionResult;
import dev.infinityagent.compaction.spi.CompactionStore;
import dev.infinityagent.compaction.spi.CompactionTokenEstimator;
import dev.infinityagent.compaction.spi.ContextCompactor;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.transcript.TranscriptEntry;
import dev.infinityagent.domain.transcript.TranscriptEntryType;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 在模型采样安全点执行预算判断、历史边界选择和 Replacement History 安装。
 */
public final class ContextCompactionService {
    private static final InfinityLogger LOGGER =
            InfinityLogger.getLogger(ContextCompactionService.class);

    private final CompactionPolicy policy;
    private final CompactionTokenEstimator tokenEstimator;
    private final ContextCompactor compactor;
    private final CompactionStore store;

    /** 创建上下文压缩服务。 */
    public ContextCompactionService(
            CompactionPolicy policy,
            CompactionTokenEstimator tokenEstimator,
            ContextCompactor compactor,
            CompactionStore store
    ) {
        this.policy = Objects.requireNonNull(policy, "policy 不能为空");
        this.tokenEstimator = Objects.requireNonNull(tokenEstimator, "tokenEstimator 不能为空");
        this.compactor = Objects.requireNonNull(compactor, "compactor 不能为空");
        this.store = Objects.requireNonNull(store, "store 不能为空");
    }

    /**
     * 达到预算阈值时尝试自动压缩；任何压缩失败都保持原历史不变。
     *
     * @param context Runtime 安全点上下文
     * @param cancellationSignal 协作式取消信号
     * @return 压缩检查结果
     */
    public CompactionDisposition compactIfNeeded(
            CompactionContext context,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(context, "context 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        if (tokenEstimator.estimate(context.visibleTranscript()) < policy.triggerTokens()) {
            return CompactionDisposition.NOT_REQUIRED;
        }

        List<TranscriptEntry> prefix = safePrefix(context.visibleTranscript());
        if (prefix.isEmpty()) {
            return CompactionDisposition.NO_SAFE_PREFIX;
        }
        long visibleHead = context.visibleTranscript().getLast().sequence();
        CompactionRequest request = new CompactionRequest(
                UUID.randomUUID(),
                context.threadId(),
                context.turnId(),
                context.taskId(),
                context.taskAttempt(),
                context.modelRef(),
                context.modelInfo(),
                prefix,
                prefix.getLast().sequence(),
                context.now()
        );

        for (int attempt = 1; attempt <= policy.maximumAttempts(); attempt++) {
            cancellationSignal.throwIfCancellationRequested();
            try {
                CompactionResult result = compactor.compact(request, cancellationSignal);
                String summary = validateSummaryBudget(result.summary());
                CompactionRecord record = new CompactionRecord(
                        request.compactionId(),
                        request.threadId(),
                        request.turnId(),
                        request.taskId(),
                        request.taskAttempt(),
                        request.compactedThroughSequence(),
                        visibleHead,
                        summary,
                        result.mode(),
                        context.now()
                );
                boolean installed = store.install(record);
                LOGGER.info(
                        installed
                                ? "infinity.agent.compaction.installed"
                                : "infinity.agent.compaction.lost_race",
                        AgentLogContext.task(
                                context.threadId(), context.turnId(), context.taskId()
                        ),
                        "attempt=" + attempt
                                + " mode=" + result.mode().name()
                                + " compactedEntries=" + prefix.size()
                );
                return installed
                        ? CompactionDisposition.INSTALLED
                        : CompactionDisposition.LOST_RACE;
            } catch (CancellationRequestedException cancelled) {
                // 用户取消优先于“压缩失败可回退”语义，不能吞掉后继续发起模型采样。
                throw cancelled;
            } catch (RuntimeException failure) {
                LOGGER.warn(
                        "infinity.agent.compaction.failed",
                        AgentLogContext.task(
                                context.threadId(), context.turnId(), context.taskId()
                        ),
                        "attempt=" + attempt
                                + " errorType=" + failure.getClass().getSimpleName()
                );
                if (attempt == policy.maximumAttempts()) {
                    // 与 Codex 的压缩失败回退一致：压缩不是删除操作，失败后继续使用
                    // 原始上下文。若随后超过模型硬窗口，供应商会返回明确错误。
                    return CompactionDisposition.FALLBACK_TO_ORIGINAL;
                }
            }
        }
        return CompactionDisposition.FALLBACK_TO_ORIGINAL;
    }

    /**
     * 选择不会拆开工具调用配对的旧历史前缀。
     */
    private List<TranscriptEntry> safePrefix(List<TranscriptEntry> entries) {
        int tentativeEnd = entries.size() - policy.retainRecentEntries();
        if (tentativeEnd <= 0) {
            return List.of();
        }

        Set<String> callsInPrefix = new HashSet<>();
        Set<String> resultsInPrefix = new HashSet<>();
        for (int index = 0; index < tentativeEnd; index++) {
            TranscriptEntry entry = entries.get(index);
            if (entry.type() == TranscriptEntryType.ASSISTANT_TOOL_CALL) {
                callsInPrefix.add(entry.callId());
            } else if (entry.type() == TranscriptEntryType.TOOL_RESULT) {
                resultsInPrefix.add(entry.callId());
            }
        }
        if (!resultsInPrefix.containsAll(callsInPrefix)) {
            // 向前收缩到最后一个不存在未配对 Tool Call 的边界。压缩不能留下模型
            // 看得见 Tool Result、却看不见对应 Function Call 的非法协议历史。
            Set<String> outstanding = new HashSet<>();
            tentativeEnd = 0;
            for (int index = 0; index < entries.size() - policy.retainRecentEntries(); index++) {
                TranscriptEntry entry = entries.get(index);
                if (entry.type() == TranscriptEntryType.ASSISTANT_TOOL_CALL) {
                    outstanding.add(entry.callId());
                } else if (entry.type() == TranscriptEntryType.TOOL_RESULT) {
                    outstanding.remove(entry.callId());
                }
                if (outstanding.isEmpty()) {
                    tentativeEnd = index + 1;
                }
            }
        }
        if (tentativeEnd <= 0) {
            return List.of();
        }
        return List.copyOf(new ArrayList<>(entries.subList(0, tentativeEnd)));
    }

    /**
     * 校验摘要预算。
     *
     * <p>不能在字符边界直接裁掉模型摘要，因为尾部通常保存未完成事项和下一动作。超限
     * 应当作为本次压缩失败参与重试；重试仍超限时继续使用原始历史。</p>
     */
    private String validateSummaryBudget(String summary) {
        String normalized = summary.strip();
        if (normalized.length() > policy.maximumSummaryCharacters()) {
            throw new IllegalArgumentException("压缩摘要超过字符预算");
        }
        return normalized;
    }
}
