package dev.infinityagent.controlplane.goal;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.store.GoalStore;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.api.RunTurnResult;
import dev.infinityagent.runtime.api.SteerTurnCommand;
import dev.infinityagent.runtime.exception.ActiveTurnExistsException;
import dev.infinityagent.runtime.exception.SteerTargetMismatchException;
import dev.infinityagent.runtime.scheduler.TaskCompletionListener;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 在 Thread 进入 Idle 后为仍处于 ACTIVE 的 Goal 启动隐藏续跑 Turn。
 *
 * <p>该流程对应 Codex Goal Extension 的 {@code on_thread_idle -> continue_if_idle}。
 * 自动续跑不会绕过 Submission、Task、Lease 或 Harness；它只生成内部 Goal 上下文，
 * 然后重新调用正常 Turn START。MySQL 多实例下若用户输入或其他节点先启动 Turn，
 * Active Turn 条件写会裁决竞争，本协调器只记录跳过。</p>
 */
public final class GoalContinuationCoordinator implements TaskCompletionListener, AutoCloseable {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            GoalContinuationCoordinator.class
    );

    private final GoalStore goalStore;
    private final AgentStateStore stateStore;
    private final GoalTurnErrorListener turnErrorReconciler;
    private final ObjectProvider<AgentRuntime> runtimeProvider;
    private final ExecutorService continuationExecutor;
    private final Set<UUID> scheduledThreads = ConcurrentHashMap.newKeySet();

    /**
     * 创建 Goal Idle continuation 协调器。
     *
     * @param goalStore Goal 当前事实存储
     * @param stateStore 活动 Task 与 Turn 事实存储
     * @param turnErrorReconciler 终止错误恢复对账器
     * @param runtimeProvider 延迟解析 Agent Runtime，避免 Spring Bean 构造环
     */
    public GoalContinuationCoordinator(
            GoalStore goalStore,
            AgentStateStore stateStore,
            GoalTurnErrorListener turnErrorReconciler,
            ObjectProvider<AgentRuntime> runtimeProvider
    ) {
        this.goalStore = Objects.requireNonNull(goalStore, "goalStore 不能为空");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.turnErrorReconciler = Objects.requireNonNull(
                turnErrorReconciler,
                "turnErrorReconciler 不能为空"
        );
        this.runtimeProvider = Objects.requireNonNull(runtimeProvider, "runtimeProvider 不能为空");
        this.continuationExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 成功 Task 已释放调度资源后，检查同一 Thread 是否仍需要继续 Goal。
     */
    @Override
    public void onTaskCompleted(AgentTask task, RunTurnResult result) {
        Objects.requireNonNull(task, "task 不能为空");
        Objects.requireNonNull(result, "result 不能为空");
        continueIfActive(task.threadId());
    }

    /**
     * 应用启动完成后恢复进程退出前处于 Idle 的 ACTIVE Goal。
     *
     * <p>只读取持久化 Goal 列表；真正的活动 Turn 唯一性仍由 Runtime Store 裁决。</p>
     *
     * @param ignored Spring Boot 启动完成事件
     */
    @EventListener(ApplicationReadyEvent.class)
    public void restoreActiveGoals(ApplicationReadyEvent ignored) {
        for (ThreadGoal goal : goalStore.listContinuableGoals()) {
            continueIfActive(goal.threadId());
        }
    }

    /**
     * 幂等申请指定 Thread 的 Goal continuation。
     *
     * @param threadId 候选 Thread
     */
    public void continueIfActive(UUID threadId) {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        if (!scheduledThreads.add(threadId)) {
            return;
        }
        continuationExecutor.submit(() -> runContinuation(threadId));
    }

    /**
     * 在控制面更新活动 Goal objective 后，把新 revision 作为内部上下文送入当前 Turn。
     *
     * <p>该流程对应 Codex Goal Extension 的 {@code inject_if_running}，并在 Steer 之后继续执行
     * {@code continue_if_idle}。异步任务会重新校验 goalId/revision，避免较旧的控制面更新在
     * 排队期间覆盖更新后的 Goal。</p>
     *
     * @param updatedGoal 已提交控制面事务的新 Goal 快照
     */
    public void objectiveUpdated(ThreadGoal updatedGoal) {
        Objects.requireNonNull(updatedGoal, "updatedGoal 不能为空");
        continuationExecutor.submit(() -> runObjectiveUpdate(updatedGoal));
    }

    /**
     * 在持久化 Goal fence 仍为当前值时 Steer 活动 Turn，并随后检查 Idle continuation。
     */
    private void runObjectiveUpdate(ThreadGoal expectedGoal) {
        UUID threadId = expectedGoal.threadId();
        boolean shouldContinue = false;
        try {
            ThreadGoal current = goalStore.findByThreadId(threadId).orElse(null);
            if (current == null
                    || !current.goalId().equals(expectedGoal.goalId())
                    || current.revision() != expectedGoal.revision()) {
                // 控制面更新是异步投递的；只有仍然指向当前 Goal revision 的上下文才允许进入 Turn。
                LOGGER.info(
                        "infinity.agent.goal.objective_steer_skipped",
                        AgentLogContext.thread(threadId),
                        "reason=STALE_GOAL_FENCE goalId=" + expectedGoal.goalId()
                                + " revision=" + expectedGoal.revision()
                );
                return;
            }
            if (current.status() != GoalStatus.ACTIVE) {
                return;
            }
            shouldContinue = true;

            AgentRuntime runtime = runtimeProvider.getIfAvailable();
            if (runtime == null) {
                LOGGER.warn(
                        "infinity.agent.goal.objective_steer_skipped",
                        AgentLogContext.thread(threadId),
                        "reason=RUNTIME_UNAVAILABLE goalId=" + current.goalId()
                                + " revision=" + current.revision()
                );
                return;
            }

            goalStore.findByThreadId(threadId).ifPresent(latest -> {
                if (!latest.goalId().equals(current.goalId())
                        || latest.revision() != current.revision()) {
                    return;
                }
                steerActiveTurn(runtime, latest);
            });
        } catch (RuntimeException failure) {
            // Goal 更新已经提交，投递失败只能作为可重试的运行时协调错误记录，不能让控制面
            // 返回“更新失败”并诱导调用方用旧 fence 重复写入。
            LOGGER.warn(
                    "infinity.agent.goal.objective_steer_failed",
                    AgentLogContext.thread(threadId),
                    "goalId=" + expectedGoal.goalId() + " revision=" + expectedGoal.revision()
                            + " errorType=" + failure.getClass().getSimpleName()
            );
        } finally {
            // Codex 在 inject_if_running 后仍尝试 idle continuation；若活动 Turn 已经结束，
            // 正常 START 路径会接力，若仍在运行则 Active Turn 条件写会安全跳过。
            if (shouldContinue) {
                continueIfActive(threadId);
            }
        }
    }

    /**
     * 使用活动 Turn 标识作为 fencing 投递 INTERNAL_CONTEXT Steer。
     */
    private void steerActiveTurn(AgentRuntime runtime, ThreadGoal goal) {
        stateStore.findActiveTaskForThread(goal.threadId()).ifPresent(activeTask -> {
            UUID messageId = UUID.nameUUIDFromBytes((
                    "goal-objective-updated:" + goal.goalId() + ":" + goal.revision()
            ).getBytes(StandardCharsets.UTF_8));
            try {
                runtime.steerTurn(new SteerTurnCommand(
                        goal.threadId(),
                        activeTask.turnId(),
                        messageId,
                        dev.infinityagent.domain.turn.TurnInputKind.INTERNAL_CONTEXT,
                        GoalContextFragments.objectiveUpdated(goal)
                ));
                LOGGER.info(
                        "infinity.agent.goal.objective_steered",
                        AgentLogContext.thread(goal.threadId()),
                        "goalId=" + goal.goalId() + " revision=" + goal.revision()
                                + " turnId=" + activeTask.turnId()
                );
            } catch (SteerTargetMismatchException race) {
                // 活动 Turn 在查询与写入 Inbox 之间结束属于正常竞争；finally 中的 continuation
                // 会重新走 START 条件写，不能把该上下文漂移到另一个 Turn。
                LOGGER.info(
                        "infinity.agent.goal.objective_steer_skipped",
                        AgentLogContext.thread(goal.threadId()),
                        "reason=TURN_CHANGED goalId=" + goal.goalId()
                                + " revision=" + goal.revision()
                );
            }
        });
    }

    /** 在独立虚拟线程中重新读取 Goal，并通过正常 Runtime 入口启动新 Turn。 */
    private void runContinuation(UUID threadId) {
        try {
            // Task 失败和 Goal 生命周期扩展分属两个提交边界。进程若恰好在两者之间退出，启动扫描
            // 必须先重放 on_turn_error 语义，再判断 ACTIVE，避免把已经失败的长期目标继续 START。
            GoalTurnErrorReconciliation reconciliation =
                    turnErrorReconciler.reconcileLatestFailedTurn(threadId);
            if (reconciliation != GoalTurnErrorReconciliation.NOT_APPLICABLE) {
                LOGGER.info(
                        "infinity.agent.goal.continuation_skipped",
                        AgentLogContext.thread(threadId),
                        "reason=TURN_ERROR_" + reconciliation.name()
                );
                return;
            }
            ThreadGoal goal = goalStore.findByThreadId(threadId).orElse(null);
            if (goal == null || goal.status() != GoalStatus.ACTIVE) {
                return;
            }
            AgentRuntime runtime = runtimeProvider.getIfAvailable();
            if (runtime == null) {
                LOGGER.warn(
                        "infinity.agent.goal.continuation_skipped",
                        AgentLogContext.thread(threadId),
                        "reason=RUNTIME_UNAVAILABLE"
                );
                return;
            }
            runtime.submitTurn(RunTurnCommand.internalContext(
                    threadId,
                    GoalContextFragments.continuation(goal)
            ));
            LOGGER.info(
                    "infinity.agent.goal.continuation_started",
                    AgentLogContext.thread(threadId),
                    "goalId=" + goal.goalId() + " revision=" + goal.revision()
            );
        } catch (ActiveTurnExistsException concurrentWork) {
            // 与 Codex try_start_turn_if_idle 一致：用户或其他 continuation 抢先启动时跳过，
            // 不能把内部上下文 Steer 到一个来源不明的活动 Turn。
            LOGGER.info(
                    "infinity.agent.goal.continuation_skipped",
                    AgentLogContext.thread(threadId),
                    "reason=THREAD_NOT_IDLE"
            );
        } catch (RuntimeException failure) {
            LOGGER.warn(
                    "infinity.agent.goal.continuation_failed",
                    AgentLogContext.thread(threadId),
                    "errorType=" + failure.getClass().getSimpleName()
            );
        } finally {
            scheduledThreads.remove(threadId);
        }
    }

    /** 关闭自动 continuation 虚拟线程执行器。 */
    @Override
    public void close() {
        continuationExecutor.close();
    }
}
