package dev.infinityagent.memory.service;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.memory.model.MemoryCandidate;
import dev.infinityagent.memory.model.MemoryConsolidation;
import dev.infinityagent.memory.model.MemoryExtraction;
import dev.infinityagent.memory.model.MemorySource;
import dev.infinityagent.memory.spi.MemoryModel;
import dev.infinityagent.memory.spi.MemorySourceReader;
import dev.infinityagent.memory.spi.MemoryStore;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * 编排 Codex 风格的并行 Rollout 提取和全局串行记忆整合。
 */
public final class MemoryPipeline {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(MemoryPipeline.class);

    private final String owner;
    private final MemoryPipelinePolicy policy;
    private final MemoryStore store;
    private final MemorySourceReader sourceReader;
    private final MemoryModel memoryModel;
    private final Clock clock;
    private final ExecutorService extractionExecutor;

    /** 创建记忆流水线。 */
    public MemoryPipeline(
            String owner,
            MemoryPipelinePolicy policy,
            MemoryStore store,
            MemorySourceReader sourceReader,
            MemoryModel memoryModel,
            Clock clock,
            ExecutorService extractionExecutor
    ) {
        this.owner = requireText(owner, "owner");
        this.policy = Objects.requireNonNull(policy, "policy 不能为空");
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.sourceReader = Objects.requireNonNull(sourceReader, "sourceReader 不能为空");
        this.memoryModel = Objects.requireNonNull(memoryModel, "memoryModel 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        this.extractionExecutor = Objects.requireNonNull(
                extractionExecutor,
                "extractionExecutor 不能为空"
        );
    }

    /**
     * 执行一次有界 Phase 1 和最多一次全局 Phase 2。
     */
    public void runOnce(CancellationSignal cancellationSignal) {
        Instant now = clock.instant();
        List<MemoryCandidate> claimed = store.claimCandidates(
                owner,
                now,
                now.plus(policy.leaseDuration()),
                policy.extractionBatchSize()
        );
        // 每个候选拥有独立租约和失败结果。这里显式使用控制面提供的有界执行器，
        // 不进入 ForkJoinPool.commonPool，避免后台记忆提取抢占 Runtime 与宿主机 CPU。
        List<Future<?>> futures = new ArrayList<>(claimed.size());
        for (MemoryCandidate candidate : claimed) {
            futures.add(extractionExecutor.submit(
                    () -> extract(candidate, cancellationSignal)
            ));
        }
        waitForExtractions(futures, cancellationSignal);
        consolidate(cancellationSignal);
    }

    /**
     * 等待本批阶段一提取结束，并把线程中断转换为协作式取消。
     */
    private void waitForExtractions(
            List<Future<?>> futures,
            CancellationSignal cancellationSignal
    ) {
        for (Future<?> future : futures) {
            cancellationSignal.throwIfCancellationRequested();
            try {
                future.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                futures.forEach(candidate -> candidate.cancel(true));
                throw new IllegalStateException("记忆提取等待被中断", interrupted);
            } catch (java.util.concurrent.ExecutionException failure) {
                if (failure.getCause() instanceof CancellationRequestedException cancelled) {
                    futures.forEach(candidate -> candidate.cancel(true));
                    throw cancelled;
                }
                // extract 已经按候选持久化失败事实；这里只记录执行器层异常并继续等待，
                // 防止一个候选破坏同批其他 Rollout 的提取与后续整合。
                LOGGER.warn(
                        "infinity.agent.memory.extraction_worker_failed",
                        AgentLogContext.empty(),
                        "errorType=" + rootCauseType(failure)
                );
            }
        }
    }

    /** 执行一个已认领候选的结构化提取。 */
    private void extract(
            MemoryCandidate candidate,
            CancellationSignal cancellationSignal
    ) {
        try {
            cancellationSignal.throwIfCancellationRequested();
            MemorySource source = sourceReader.read(candidate);
            Optional<MemoryExtraction> extraction =
                    memoryModel.extract(source, cancellationSignal);
            if (extraction.isPresent()) {
                store.completeExtraction(
                        candidate.candidateId(),
                        owner,
                        extraction.orElseThrow(),
                        clock.instant()
                );
            } else {
                store.completeWithoutOutput(
                        candidate.candidateId(),
                        owner,
                        false,
                        policy.maximumExtractionAttempts(),
                        clock.instant()
                );
            }
        } catch (CancellationRequestedException cancelled) {
            // 保留 EXTRACTING 与 Lease，让其他节点在租约到期后重领；不能把关停误记为失败。
            throw cancelled;
        } catch (RuntimeException failure) {
            store.completeWithoutOutput(
                    candidate.candidateId(),
                    owner,
                    true,
                    policy.maximumExtractionAttempts(),
                    clock.instant()
            );
            LOGGER.warn(
                    "infinity.agent.memory.extraction_failed",
                    candidate.threadId(),
                    null,
                    candidate.taskId(),
                    "attempt=" + candidate.attempt()
                            + " errorType=" + failure.getClass().getSimpleName()
            );
        }
    }

    /** 在全局租约内整合尚未消费的阶段一输出。 */
    private void consolidate(CancellationSignal cancellationSignal) {
        Instant now = clock.instant();
        if (!store.tryAcquireConsolidationLease(
                owner,
                now,
                now.plus(policy.leaseDuration())
        )) {
            return;
        }
        try {
            List<MemoryCandidate> candidates =
                    store.listExtracted(policy.consolidationBatchSize());
            if (candidates.isEmpty()) {
                store.releaseConsolidationLease(owner, clock.instant());
                return;
            }
            List<MemoryExtraction> extractions = candidates.stream()
                    .map(MemoryCandidate::extraction)
                    .toList();
            MemoryConsolidation consolidation = memoryModel.consolidate(
                    store.listDocuments(),
                    extractions,
                    cancellationSignal
            );
            boolean installed = store.installConsolidation(
                    owner,
                    candidates.stream().map(MemoryCandidate::candidateId).toList(),
                    consolidation,
                    clock.instant()
            );
            if (!installed) {
                throw new IllegalStateException("记忆整合失去全局租约");
            }
        } catch (CancellationRequestedException cancelled) {
            store.releaseConsolidationLease(owner, clock.instant());
            throw cancelled;
        } catch (RuntimeException failure) {
            store.releaseConsolidationLease(owner, clock.instant());
            LOGGER.warn(
                    "infinity.agent.memory.consolidation_failed",
                    AgentLogContext.empty(),
                    "owner=" + owner + " errorType=" + failure.getClass().getSimpleName()
            );
        }
    }

    /** 返回执行器异常的根原因类型，并兼容没有 cause 的异常包装。 */
    private static String rootCauseType(Throwable failure) {
        Throwable cause = failure.getCause();
        return (cause == null ? failure : cause).getClass().getSimpleName();
    }

    /** 校验普通文本字段。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }
}
