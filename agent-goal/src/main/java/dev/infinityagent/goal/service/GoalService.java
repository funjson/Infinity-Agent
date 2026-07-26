package dev.infinityagent.goal.service;

import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.store.GoalStore;
import dev.infinityagent.goal.store.GoalWriteResult;
import dev.infinityagent.goal.store.GoalWriteStatus;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 编排 Thread Goal 的创建、查询、状态更新、使用量记账和清除。
 *
 * <p>该服务保持 Codex Goal 的领域约束：未完成 Goal 不能被覆盖，模型侧 update_goal
 * 只能写 COMPLETE 或 BLOCKED。create_goal 何时可调用由工具描述和上层开发者指令约束；
 * 本服务不通过关键词或来源标记重复实现意图识别。</p>
 */
public final class GoalService {
    private final GoalStore goalStore;
    private final Clock clock;
    private final Supplier<UUID> goalIdSupplier;

    /**
     * 创建使用系统 UTC 时钟和随机 UUID 的生产服务。
     *
     * @param goalStore Goal 持久化端口
     */
    public GoalService(GoalStore goalStore) {
        this(goalStore, Clock.systemUTC(), UUID::randomUUID);
    }

    /**
     * 创建可注入时间和标识生成器的服务，便于确定性测试。
     *
     * @param goalStore Goal 持久化端口
     * @param clock UTC 时间来源
     * @param goalIdSupplier Goal 标识生成器
     */
    public GoalService(GoalStore goalStore, Clock clock, Supplier<UUID> goalIdSupplier) {
        this.goalStore = Objects.requireNonNull(goalStore, "goalStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.goalIdSupplier = Objects.requireNonNull(goalIdSupplier, "goalIdSupplier must not be null");
    }

    /**
     * 执行已经由显式 create_goal 工具或控制面入口表达的 Goal 创建请求。
     *
     * <p>存在 ACTIVE、PAUSED、BLOCKED 或受限 Goal 时拒绝覆盖；只有旧 Goal COMPLETE
     * 才允许以新 goalId 原子替换。</p>
     *
     * @param command 创建命令
     * @return 新建 Goal
     */
    public ThreadGoal createGoal(CreateGoalCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Instant now = clock.instant();
        ThreadGoal goal = ThreadGoal.create(
                Objects.requireNonNull(goalIdSupplier.get(), "goalIdSupplier returned null"),
                command.threadId(),
                command.objective(),
                command.tokenBudget(),
                now
        );
        GoalWriteResult result = goalStore.createOrReplaceCompleted(goal);
        if (result.status() == GoalWriteStatus.CONFLICT) {
            throw new GoalOperationException(
                    GoalErrorCode.UNFINISHED_GOAL_EXISTS,
                    "当前 Thread 仍有未完成目标，不能创建新目标"
            );
        }
        return requireAppliedGoal(result);
    }

    /**
     * 查询 Thread 当前 Goal。
     *
     * @param threadId Thread 标识
     * @return 当前 Goal；尚未创建或已清除时为空
     */
    public Optional<ThreadGoal> getGoal(UUID threadId) {
        return goalStore.findByThreadId(Objects.requireNonNull(threadId, "threadId must not be null"));
    }

    /**
     * 由模型工具更新 Goal 状态，并拒绝超出 COMPLETE、BLOCKED 的状态写入。
     *
     * @param command 带采样时 Goal 栅栏的状态更新命令
     * @return 更新后的 Goal
     */
    public ThreadGoal updateGoalFromModel(UpdateGoalStatusCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        if (command.newStatus() != GoalStatus.COMPLETE && command.newStatus() != GoalStatus.BLOCKED) {
            throw new GoalOperationException(
                    GoalErrorCode.MODEL_STATUS_NOT_ALLOWED,
                    "模型只能把目标更新为 COMPLETE 或 BLOCKED"
            );
        }
        return updateGoalStatus(command);
    }

    /**
     * 由用户或控制面写入任一公开 Goal 状态。
     *
     * @param command 带读取时 Goal 栅栏的状态更新命令
     * @return 更新后的 Goal
     */
    public ThreadGoal updateGoalFromControlPlane(UpdateGoalStatusCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        return updateGoalFromControlPlane(new UpdateGoalFromControlPlaneCommand(
                command.threadId(),
                command.expectedFence(),
                Optional.empty(),
                Optional.of(command.newStatus()),
                Optional.empty()
        ));
    }

    /**
     * 由用户或控制面部分更新已有 Goal 的正文、状态或 Token 预算。
     *
     * <p>该入口不会创建 Goal；省略字段保持不变，Store 以 goalId + revision 在单一原子写入中
     * 保存完整新快照。</p>
     *
     * @param command 带旧 Goal 栅栏和可选字段的控制面更新命令
     * @return 更新后的 Goal
     */
    public ThreadGoal updateGoalFromControlPlane(UpdateGoalFromControlPlaneCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        GoalWriteResult result = goalStore.updateFromControlPlane(
                command.threadId(),
                command.expectedFence(),
                command.objective(),
                command.status(),
                command.tokenBudget(),
                clock.instant()
        );
        return mapConditionalWrite(result);
    }

    /**
     * 对 ACTIVE/BUDGET_LIMITED Goal 原子累加使用量，并在 ACTIVE 达到预算时转为受限。
     *
     * @param command 使用量增量命令
     * @return 记账后的 Goal
     */
    public ThreadGoal recordUsage(RecordGoalUsageCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        GoalWriteResult result = goalStore.addUsage(
                command.threadId(),
                command.eventId(),
                command.expectedGoalId(),
                command.tokenDelta(),
                command.timeDeltaSeconds(),
                clock.instant()
        );
        return mapConditionalWrite(result);
    }

    /**
     * 按 Codex Turn Error 生命周期语义停止采样时仍活动的 Goal。
     *
     * <p>Store 使用 expectedGoalId 而不是后来读取到的 revision，确保 objective 的同 Goal
     * 修订不会丢掉终止错误，同时阻止旧 Turn 覆盖已经替换的新 Goal。</p>
     *
     * @param command 带稳定错误事件和采样时 Goal 身份的命令
     * @return 更新后的 Goal
     */
    public ThreadGoal stopAfterTurnError(StopGoalAfterTurnErrorCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        GoalWriteResult result = goalStore.stopAfterTurnError(
                command.threadId(),
                command.eventId(),
                command.expectedGoalId(),
                command.newStatus(),
                clock.instant()
        );
        return mapConditionalWrite(result);
    }

    /**
     * 由控制面使用 Goal 栅栏清除当前目标。
     *
     * @param command 清除命令
     */
    public void clearGoal(ClearGoalCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        GoalWriteResult result = goalStore.clear(
                command.threadId(),
                command.expectedFence(),
                clock.instant()
        );
        if (result.status() == GoalWriteStatus.NOT_FOUND) {
            throw new GoalOperationException(GoalErrorCode.GOAL_NOT_FOUND, "当前 Thread 不存在目标");
        }
        if (result.status() == GoalWriteStatus.CONFLICT) {
            throw new GoalOperationException(
                    GoalErrorCode.STALE_GOAL_REVISION,
                    "目标已经被替换或更新，请刷新后重试"
            );
        }
    }

    /**
     * 将状态写入委托给 Store 的原子 CAS，并统一转换冲突语义。
     */
    private ThreadGoal updateGoalStatus(UpdateGoalStatusCommand command) {
        GoalWriteResult result = goalStore.updateStatus(
                command.threadId(),
                command.expectedFence(),
                command.newStatus(),
                clock.instant()
        );
        return mapConditionalWrite(result);
    }

    /**
     * 把 Store 的不存在和并发冲突映射为稳定领域错误。
     */
    private static ThreadGoal mapConditionalWrite(GoalWriteResult result) {
        if (result.status() == GoalWriteStatus.NOT_FOUND) {
            throw new GoalOperationException(GoalErrorCode.GOAL_NOT_FOUND, "当前 Thread 不存在目标");
        }
        if (result.status() == GoalWriteStatus.CONFLICT) {
            throw new GoalOperationException(
                    GoalErrorCode.STALE_GOAL_REVISION,
                    "目标已经被替换或更新，请刷新后重试"
            );
        }
        return requireAppliedGoal(result);
    }

    /**
     * 提取成功写入后的 Goal，并把违反 Store 契约的空值视为程序错误。
     */
    private static ThreadGoal requireAppliedGoal(GoalWriteResult result) {
        if (result.status() != GoalWriteStatus.APPLIED || result.currentGoal().isEmpty()) {
            throw new IllegalStateException("goal store returned an invalid applied result");
        }
        return result.currentGoal().orElseThrow();
    }
}
