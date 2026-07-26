package dev.infinityagent.controlplane.goal;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.plan.PlanService;
import dev.infinityagent.goal.plan.TaskPlan;
import dev.infinityagent.goal.service.ClearGoalCommand;
import dev.infinityagent.goal.service.CreateGoalCommand;
import dev.infinityagent.goal.service.GoalService;
import dev.infinityagent.goal.service.UpdateGoalFromControlPlaneCommand;
import dev.infinityagent.runtime.store.AgentStateStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 提供显式用户 Goal 生命周期与 Task Plan 查询接口。
 *
 * <p>该 API 自身就是外部显式操作入口。模型侧 create_goal 是否调用由工具描述和开发者指令
 * 约束；控制面和 Goal Service 都不通过 Prompt 关键词自行实现意图识别。</p>
 */
@RestController
@RequestMapping("/api/v1")
public final class GoalController {
    private final GoalService goalService;
    private final PlanService planService;
    private final GoalContinuationCoordinator continuationCoordinator;
    private final AgentStateStore stateStore;

    /**
     * 创建 Goal 与 Plan 控制器。
     *
     * @param goalService Goal 应用服务
     * @param planService Plan 查询服务
     * @param continuationCoordinator Goal continuation 协调器
     * @param stateStore Agent 状态存储
     */
    public GoalController(
            GoalService goalService,
            PlanService planService,
            GoalContinuationCoordinator continuationCoordinator,
            AgentStateStore stateStore
    ) {
        this.goalService = Objects.requireNonNull(goalService, "goalService 不能为空");
        this.planService = Objects.requireNonNull(planService, "planService 不能为空");
        this.continuationCoordinator = Objects.requireNonNull(
                continuationCoordinator,
                "continuationCoordinator 不能为空"
        );
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
    }

    /**
     * 为已有 Thread 显式创建一个持久化 Goal，并在 Thread 空闲时触发正常续跑。
     *
     * @param threadId Thread 标识
     * @param request 用户明确提交的目标和可选 Token 预算
     * @return 新建 Goal
     */
    @PostMapping("/threads/{threadId}/goal")
    @ResponseStatus(HttpStatus.CREATED)
    public ThreadGoal createGoal(
            @PathVariable UUID threadId,
            @Valid @RequestBody CreateGoalRequest request
    ) {
        requireThread(threadId);
        ThreadGoal goal = goalService.createGoal(new CreateGoalCommand(
                threadId,
                request.objective(),
                request.tokenBudget()
        ));
        // GoalStore 在持久化事务提交后记录唯一状态事件；控制器不重复记录同一事实，
        // 避免一次 HTTP 请求在日志中看起来像发生了两次 Goal 创建。
        continuationCoordinator.continueIfActive(threadId);
        return goal;
    }

    /** 查询 Thread 当前 Goal。 */
    @GetMapping("/threads/{threadId}/goal")
    public ThreadGoal getGoal(@PathVariable UUID threadId) {
        requireThread(threadId);
        return goalService.getGoal(threadId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "当前 Thread 不存在 Goal")
        );
    }

    /**
     * 使用 goalId 与 revision fence 部分更新已有 Goal。
     *
     * @param threadId Thread 标识
     * @param request 可选正文、状态、预算和旧快照 fence
     * @return 更新后的 Goal
     */
    @PatchMapping("/threads/{threadId}/goal")
    public ThreadGoal updateGoal(
            @PathVariable UUID threadId,
            @Valid @RequestBody UpdateGoalRequest request
    ) {
        requireThread(threadId);
        ThreadGoal previous = goalService.getGoal(threadId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "当前 Thread 不存在 Goal")
        );
        ThreadGoal goal = goalService.updateGoalFromControlPlane(new UpdateGoalFromControlPlaneCommand(
                threadId,
                new GoalRevisionFence(request.goalId(), request.revision()),
                Optional.ofNullable(request.objective()),
                Optional.ofNullable(request.status()),
                Optional.ofNullable(request.tokenBudget())
        ));
        // GoalStore 负责记录已提交的新 revision；这里只编排提交后的 Steer/continuation。
        if (goal.status() == GoalStatus.ACTIVE) {
            boolean objectiveChanged = request.objective() != null
                    && !previous.objective().equals(goal.objective());
            if (objectiveChanged) {
                // Codex 对活动 Goal 的 objective 更新先注入当前 Turn，再检查 Thread 是否已经 Idle。
                // 协调器会重新校验 goalId/revision，避免异步投递旧目标正文。
                continuationCoordinator.objectiveUpdated(goal);
            } else {
                continuationCoordinator.continueIfActive(threadId);
            }
        }
        return goal;
    }

    /**
     * 使用旧 Goal fence 清除当前目标。
     *
     * @param threadId Thread 标识
     * @param goalId 预期 Goal 标识
     * @param revision 预期 Goal 修订
     */
    @DeleteMapping("/threads/{threadId}/goal/{goalId}/{revision}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearGoal(
            @PathVariable UUID threadId,
            @PathVariable UUID goalId,
            @PathVariable @Positive long revision
    ) {
        requireThread(threadId);
        goalService.clearGoal(new ClearGoalCommand(
                threadId,
                new GoalRevisionFence(goalId, revision)
        ));
        // 清除事实由 GoalStore 在条件删除成功后记录，控制器不产生重复状态日志。
    }

    /** 查询指定 Task 最近一次完整 update_plan 快照。 */
    @GetMapping("/tasks/{taskId}/plan")
    public TaskPlan getPlan(@PathVariable UUID taskId) {
        if (stateStore.findTask(taskId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Task 不存在");
        }
        return planService.getPlan(taskId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "当前 Task 尚无 Plan")
        );
    }

    /** 拒绝为不存在的 Thread 创建旁路 Goal。 */
    private void requireThread(UUID threadId) {
        if (stateStore.findThread(threadId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Thread 不存在");
        }
    }

    /**
     * 表示用户显式提交的 Goal 创建请求。
     *
     * @param objective 完整目标正文
     * @param tokenBudget 可选显式 Token 预算
     */
    public record CreateGoalRequest(
            @NotBlank String objective,
            @Positive Long tokenBudget
    ) {
    }

    /**
     * 表示带旧 Goal fence 的控制面部分更新。
     *
     * @param goalId 预期 Goal 标识
     * @param revision 预期 Goal 修订
     * @param objective 可选新目标正文
     * @param status 可选新状态
     * @param tokenBudget 可选新 Token 预算
     */
    public record UpdateGoalRequest(
            @NotNull UUID goalId,
            @Positive long revision,
            String objective,
            GoalStatus status,
            @Positive Long tokenBudget
    ) {
        /** 校验 Patch 至少包含一个字段，并拒绝显式空目标。 */
        public UpdateGoalRequest {
            if (objective != null && objective.isBlank()) {
                throw new IllegalArgumentException("objective 不能为空白文本");
            }
            if (objective == null && status == null && tokenBudget == null) {
                throw new IllegalArgumentException("Goal Patch 至少需要一个更新字段");
            }
        }
    }
}
