package dev.infinityagent.runtime.scheduler;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.StaticModelInfoCatalog;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.cancellation.TaskAbortReason;
import dev.infinityagent.runtime.config.AgentHarnessConfig;
import dev.infinityagent.runtime.harness.AgentHarness;
import dev.infinityagent.runtime.harness.RegularSessionTask;
import dev.infinityagent.runtime.model.ModelInvocationRuntime;
import dev.infinityagent.runtime.step.StepContextFactory;
import dev.infinityagent.runtime.step.WorldStateProvider;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.store.InMemoryAgentStateStore;
import dev.infinityagent.runtime.tool.ToolCallRuntime;
import dev.infinityagent.runtime.tool.ToolAuthorizationRuntime;
import dev.infinityagent.runtime.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证调度器在持久化清理与中断终结失败时仍能回收 JVM 内资源。
 */
final class AgentTaskSchedulerReliabilityTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-07-18T00:00:00Z"),
            ZoneOffset.UTC
    );
    private static final ModelRef MODEL = new ModelRef("test", "scheduler-reliability");

    /**
     * 验证成功终态之后的 Lease 释放故障不会覆盖业务结果或泄漏调度槽位。
     */
    @Test
    void leaseReleaseFailureAfterCompletionMustNotOverrideResult() {
        FaultInjectingStore faultStore = new FaultInjectingStore();
        faultStore.failLeaseRelease.set(true);
        try (SchedulerFixture fixture = SchedulerFixture.create(
                faultStore,
                (request, cancellation) -> finalStep("completed"),
                Executors.newVirtualThreadPerTaskExecutor(),
                Duration.ofSeconds(2),
                1
        )) {
            UUID threadId = fixture.createThread();
            RunTurnCommand command = new RunTurnCommand(threadId, "complete despite lease cleanup failure");

            RunTurnResult result = fixture.runtime.runTurn(command);

            assertEquals(TaskStatus.COMPLETED, result.taskStatus());
            assertFalse(fixture.scheduler.isRunning(command.taskId()));
            assertTrue(faultStore.releaseAttempts.get() > 0);

            // 第一项任务的本地槽位必须已经释放；否则最大并发为一时第二项任务会永久阻塞。
            UUID secondThreadId = fixture.createThread();
            RunTurnResult second = fixture.runtime.runTurn(new RunTurnCommand(
                    secondThreadId,
                    "prove scheduler capacity was released"
            ));
            assertEquals(TaskStatus.COMPLETED, second.taskStatus());
        }
    }

    /**
     * 验证执行器拒绝任务且 Lease 清理失败时，本地映射和准入槽位仍然被释放。
     */
    @Test
    void rejectedAdmissionMustCleanLocalStateWhenLeaseReleaseFails() {
        FaultInjectingStore faultStore = new FaultInjectingStore();
        faultStore.failLeaseRelease.set(true);
        RejectFirstExecutor executor = new RejectFirstExecutor();
        try (SchedulerFixture fixture = SchedulerFixture.create(
                faultStore,
                (request, cancellation) -> finalStep("accepted after rejection"),
                executor,
                Duration.ofSeconds(2),
                1
        )) {
            UUID threadId = fixture.createThread();
            RunTurnCommand rejected = new RunTurnCommand(threadId, "first submission is rejected");

            RejectedExecutionException rejection = assertThrows(
                    RejectedExecutionException.class,
                    () -> fixture.runtime.submitTurn(rejected)
            );
            assertEquals("controlled first-task rejection", rejection.getMessage());
            assertFalse(fixture.scheduler.isRunning(rejected.taskId()));
            assertTrue(faultStore.releaseAttempts.get() > 0);

            // 同一 Thread 的拒绝分配已由 Submission Loop 收口；再次提交能够证明
            // runningByThread 与 admissionSlots 均未因 Lease 释放异常而泄漏。
            RunTurnResult accepted = fixture.runtime.runTurn(new RunTurnCommand(
                    threadId,
                    "second submission must be admitted"
            ));
            assertEquals(TaskStatus.COMPLETED, accepted.taskStatus());
        }
    }

    /**
     * 验证排队任务观察取消后，如果 Harness 中断事务失败，completion 仍以原异常完成。
     */
    @Test
    void cooperativeCancellationAbortFailureMustCompleteExceptionally() throws Exception {
        FaultInjectingStore faultStore = new FaultInjectingStore();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch firstRelease = new CountDownLatch(1);
        ModelGateway model = (request, cancellation) -> {
            if (firstEntered.getCount() > 0) {
                firstEntered.countDown();
                awaitRelease(firstRelease, cancellation);
            }
            return finalStep("first task released");
        };
        try (SchedulerFixture fixture = SchedulerFixture.create(
                faultStore,
                model,
                Executors.newVirtualThreadPerTaskExecutor(),
                Duration.ofSeconds(2),
                1
        )) {
            UUID firstThread = fixture.createThread();
            var first = fixture.runtime.submitTurn(new RunTurnCommand(firstThread, "occupy capacity"));
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));

            UUID queuedThread = fixture.createThread();
            RunTurnCommand queuedCommand = new RunTurnCommand(queuedThread, "wait for capacity");
            var queued = fixture.runtime.submitTurn(queuedCommand);
            faultStore.failFindTaskId = queuedCommand.taskId();

            assertTrue(fixture.scheduler.interrupt(
                    queuedCommand.taskId(),
                    TaskAbortReason.USER_INTERRUPTED
            ));
            ExecutionException failure = assertThrows(
                    ExecutionException.class,
                    () -> queued.taskHandle().completion().get(2, TimeUnit.SECONDS)
            );
            assertEquals(IllegalStateException.class, failure.getCause().getClass());
            assertEquals("controlled task read failure", failure.getCause().getMessage());
            assertFalse(fixture.scheduler.isRunning(queuedCommand.taskId()));

            faultStore.failFindTaskId = null;
            firstRelease.countDown();
            assertEquals(
                    TaskStatus.COMPLETED,
                    first.taskHandle().completion().get(2, TimeUnit.SECONDS).taskStatus()
            );
        } finally {
            firstRelease.countDown();
        }
    }

    /**
     * 验证不合作任务触发强制终止时，Harness 故障也不能阻止 Future 取消和本地回收。
     */
    @Test
    void forcedAbortFailureMustStillCancelFutureAndFinish() throws Exception {
        FaultInjectingStore faultStore = new FaultInjectingStore();
        CountDownLatch modelEntered = new CountDownLatch(1);
        CountDownLatch modelRelease = new CountDownLatch(1);
        CountDownLatch futureInterrupted = new CountDownLatch(1);
        ModelGateway uncooperative = (request, cancellation) -> {
            modelEntered.countDown();
            awaitUncooperativeRelease(modelRelease, futureInterrupted);
            return finalStep("late model result");
        };
        try (SchedulerFixture fixture = SchedulerFixture.create(
                faultStore,
                uncooperative,
                Executors.newVirtualThreadPerTaskExecutor(),
                Duration.ofMillis(40),
                1
        )) {
            UUID threadId = fixture.createThread();
            RunTurnCommand command = new RunTurnCommand(threadId, "ignore cooperative cancellation");
            var receipt = fixture.runtime.submitTurn(command);
            assertTrue(modelEntered.await(2, TimeUnit.SECONDS));
            faultStore.failFindTaskId = command.taskId();

            assertTrue(fixture.scheduler.interrupt(command.taskId(), TaskAbortReason.USER_INTERRUPTED));
            ExecutionException failure = assertThrows(
                    ExecutionException.class,
                    () -> receipt.taskHandle().completion().get(2, TimeUnit.SECONDS)
            );
            assertEquals(IllegalStateException.class, failure.getCause().getClass());
            assertEquals("controlled task read failure", failure.getCause().getMessage());
            assertTrue(futureInterrupted.await(2, TimeUnit.SECONDS));
            assertFalse(fixture.scheduler.isRunning(command.taskId()));
        } finally {
            modelRelease.countDown();
        }
    }

    /**
     * 创建一个不含工具调用的模型最终步骤。
     *
     * @param text 最终文本
     * @return 模型最终步骤
     */
    private static ModelStep finalStep(String text) {
        return new ModelStep(
                List.of(new ModelTextOutput(text)),
                ModelStopReason.FINAL,
                ModelUsage.unknown()
        );
    }

    /**
     * 等待测试释放信号，并在协作式取消到达时抛出稳定取消异常。
     *
     * @param release 测试释放信号
     * @param cancellation Runtime 取消信号
     */
    private static void awaitRelease(
            CountDownLatch release,
            CancellationSignal cancellation
    ) {
        while (release.getCount() > 0) {
            cancellation.throwIfCancellationRequested();
            try {
                release.await(10, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                cancellation.throwIfCancellationRequested();
            }
        }
    }

    /**
     * 模拟忽略协作式取消的供应商调用，但记录 Future 中断并等待测试显式释放。
     *
     * @param release 测试释放信号
     * @param interrupted Future 中断观察信号
     */
    private static void awaitUncooperativeRelease(
            CountDownLatch release,
            CountDownLatch interrupted
    ) {
        while (release.getCount() > 0) {
            try {
                release.await(10, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                interrupted.countDown();
                // 该模型刻意不响应线程中断，用于验证调度器仍会完成本地终态屏障。
            }
        }
    }

    /**
     * 组装只用于调度器可靠性测试的完整 Runtime，避免使用编译桩替代真实执行链。
     */
    private static final class SchedulerFixture implements AutoCloseable {
        private final FaultInjectingStore faultStore;
        private final ExecutorService toolExecutor;
        private final ScheduledExecutorService heartbeatExecutor;
        private final AgentTaskScheduler scheduler;
        private final AgentRuntime runtime;

        /**
         * 保存已经组装好的测试 Runtime 组件。
         */
        private SchedulerFixture(
                FaultInjectingStore faultStore,
                ExecutorService toolExecutor,
                ScheduledExecutorService heartbeatExecutor,
                AgentTaskScheduler scheduler,
                AgentRuntime runtime
        ) {
            this.faultStore = faultStore;
            this.toolExecutor = toolExecutor;
            this.heartbeatExecutor = heartbeatExecutor;
            this.scheduler = scheduler;
            this.runtime = runtime;
        }

        /**
         * 使用真实 Harness、SessionTask 和内存持久化实现创建测试 Runtime。
         *
         * @param faultStore 可控故障存储代理
         * @param model 测试模型网关
         * @param taskExecutor 调度任务执行器
         * @param cancellationTimeout 协作式取消宽限期
         * @param maxConcurrentTasks 最大并发任务数
         * @return 可自动关闭的测试夹具
         */
        private static SchedulerFixture create(
                FaultInjectingStore faultStore,
                ModelGateway model,
                ExecutorService taskExecutor,
                Duration cancellationTimeout,
                int maxConcurrentTasks
        ) {
            AgentStateStore store = faultStore.proxy;
            WorldStateProvider worldState = WorldStateProvider.fixed("scheduler-test-revision");
            ToolRegistry tools = new ToolRegistry(List.of());
            StaticModelInfoCatalog modelInfoCatalog = new StaticModelInfoCatalog(Map.of(
                    MODEL,
                    new ModelInfo(
                            MODEL,
                            ModelProtocol.FAKE,
                            ModelCapabilities.compatibleDefault(),
                            "测试基础指令",
                            "default-v1",
                            "default-route-v1"
                    )
            ));
            ExecutorService toolExecutor = Executors.newVirtualThreadPerTaskExecutor();
            ScheduledExecutorService heartbeatExecutor = Executors.newSingleThreadScheduledExecutor();
            AgentHarnessConfig config = new AgentHarnessConfig(
                    4,
                    1024,
                    true,
                    0,
                    Duration.ofMillis(1),
                    Duration.ofMillis(1),
                    cancellationTimeout,
                    Duration.ofSeconds(30),
                    maxConcurrentTasks,
                    4
            );
            StepContextFactory stepContextFactory = new StepContextFactory(worldState, tools);
            ModelInvocationRuntime modelRuntime = new ModelInvocationRuntime(
                    model,
                    store,
                    CLOCK,
                    0,
                    Duration.ofMillis(1),
                    Duration.ofMillis(1),
                    (duration, cancellation) -> cancellation.throwIfCancellationRequested()
            );
            ToolCallRuntime toolRuntime = new ToolCallRuntime(
                    store,
                    worldState,
                    ToolAuthorizationRuntime.trustCatalogForTests(),
                    toolExecutor,
                    CLOCK
            );
            AgentHarness harness = new AgentHarness(
                    store,
                    stepContextFactory,
                    modelInfoCatalog,
                    modelRuntime,
                    toolRuntime,
                    CLOCK,
                    List.of(new RegularSessionTask())
            );
            AgentTaskScheduler scheduler = new AgentTaskScheduler(
                    store,
                    harness,
                    CLOCK,
                    Duration.ofSeconds(30),
                    cancellationTimeout,
                    maxConcurrentTasks,
                    4,
                    "scheduler-reliability-test",
                    taskExecutor,
                    heartbeatExecutor
            );
            AgentRuntime runtime = new AgentRuntime(
                    store,
                    scheduler,
                    modelInfoCatalog,
                    config,
                    CLOCK
            );
            return new SchedulerFixture(
                    faultStore,
                    toolExecutor,
                    heartbeatExecutor,
                    scheduler,
                    runtime
            );
        }

        /**
         * 在故障代理之后创建测试 Thread。
         *
         * @return 新 Thread 标识
         */
        private UUID createThread() {
            UUID threadId = UUID.randomUUID();
            faultStore.proxy.createThread(threadId, MODEL, CLOCK.instant());
            return threadId;
        }

        /**
         * 关闭提交循环、调度执行器、心跳执行器和工具执行器。
         */
        @Override
        public void close() {
            runtime.close();
            heartbeatExecutor.shutdownNow();
            toolExecutor.shutdownNow();
        }
    }

    /**
     * 通过 JDK 动态代理在真实内存存储前注入 Lease 与任务读取故障。
     */
    private static final class FaultInjectingStore {
        private final InMemoryAgentStateStore delegate = new InMemoryAgentStateStore();
        private final AtomicBoolean failLeaseRelease = new AtomicBoolean();
        private final AtomicInteger releaseAttempts = new AtomicInteger();
        private final AgentStateStore proxy;
        private volatile UUID failFindTaskId;

        /**
         * 创建保留全部真实存储行为、仅拦截指定故障点的代理。
         */
        private FaultInjectingStore() {
            this.proxy = (AgentStateStore) Proxy.newProxyInstance(
                    AgentStateStore.class.getClassLoader(),
                    new Class<?>[]{AgentStateStore.class},
                    this::invoke
            );
        }

        /**
         * 拦截受控故障点，其余调用通过反射原样委派给真实内存实现。
         *
         * @param ignoredProxy JDK 代理实例
         * @param method 被调用的存储方法
         * @param arguments 调用参数
         * @return 委派结果
         * @throws Throwable 保留真实存储或受控故障的异常类型
         */
        private Object invoke(Object ignoredProxy, Method method, Object[] arguments) throws Throwable {
            if (method.getName().equals("releaseTaskLease")) {
                releaseAttempts.incrementAndGet();
                if (failLeaseRelease.get()) {
                    throw new IllegalStateException("controlled lease release failure");
                }
            }
            if (method.getName().equals("findTask")
                    && failFindTaskId != null
                    && failFindTaskId.equals(arguments[0])) {
                throw new IllegalStateException("controlled task read failure");
            }
            try {
                return method.invoke(delegate, arguments);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }
    }

    /**
     * 第一次执行请求固定拒绝、后续请求委派给真实单线程执行器的测试执行器。
     */
    private static final class RejectFirstExecutor extends AbstractExecutorService {
        private final ExecutorService delegate = Executors.newSingleThreadExecutor();
        private final AtomicBoolean rejectNext = new AtomicBoolean(true);

        /**
         * 停止底层真实执行器。
         */
        @Override
        public void shutdown() {
            delegate.shutdown();
        }

        /**
         * 立即停止底层真实执行器。
         *
         * @return 尚未执行的任务
         */
        @Override
        public List<Runnable> shutdownNow() {
            return delegate.shutdownNow();
        }

        /**
         * 判断执行器是否已经收到关闭请求。
         *
         * @return 已关闭时返回 {@code true}
         */
        @Override
        public boolean isShutdown() {
            return delegate.isShutdown();
        }

        /**
         * 判断执行器是否已经完全终止。
         *
         * @return 已终止时返回 {@code true}
         */
        @Override
        public boolean isTerminated() {
            return delegate.isTerminated();
        }

        /**
         * 等待底层真实执行器终止。
         *
         * @param timeout 最大等待时长
         * @param unit 时长单位
         * @return 在期限内终止时返回 {@code true}
         * @throws InterruptedException 当前线程被中断时抛出
         */
        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }

        /**
         * 第一次调用固定拒绝，后续调用交给真实执行器。
         *
         * @param command 待执行任务
         */
        @Override
        public void execute(Runnable command) {
            if (rejectNext.compareAndSet(true, false)) {
                throw new RejectedExecutionException("controlled first-task rejection");
            }
            delegate.execute(command);
        }
    }
}
