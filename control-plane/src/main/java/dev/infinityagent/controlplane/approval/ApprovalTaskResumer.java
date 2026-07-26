package dev.infinityagent.controlplane.approval;

import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.exception.TaskLeaseUnavailableException;
import dev.infinityagent.runtime.scheduler.AgentTaskScheduler;
import dev.infinityagent.runtime.store.AgentStateStore;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

/**
 * 在审批事务把 Task 重新推进到 {@code QUEUED} 后触发本节点调度。
 *
 * <p>该组件是 Control Plane 的应用适配，不重新修改审批或任务状态。若本节点没有容量或
 * 其他节点已取得 Lease，任务仍保留为可恢复事实，由周期恢复扫描继续处理。</p>
 */
@Component
public final class ApprovalTaskResumer {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(ApprovalTaskResumer.class);

    private final AgentStateStore stateStore;
    private final AgentTaskScheduler scheduler;

    /**
     * 创建审批后任务恢复协调器。
     *
     * @param stateStore 持久化任务状态端口
     * @param scheduler 当前控制面任务调度器
     */
    public ApprovalTaskResumer(AgentStateStore stateStore, AgentTaskScheduler scheduler) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler 不能为空");
    }

    /**
     * 根据数据库中最新 Task 状态幂等触发调度。
     *
     * @param taskId 审批请求绑定的任务标识
     * @return 当前节点对恢复动作的处理结果
     */
    public ApprovalResumeDisposition resume(UUID taskId) {
        Objects.requireNonNull(taskId, "taskId 不能为空");
        AgentTask task = stateStore.findTask(taskId).orElse(null);
        if (task == null || task.status().isTerminal()) {
            return ApprovalResumeDisposition.TERMINAL;
        }
        if (scheduler.isRunning(taskId)) {
            return ApprovalResumeDisposition.ALREADY_RUNNING;
        }
        if (task.status() == TaskStatus.RUNNING || task.status() == TaskStatus.RECOVERING) {
            return ApprovalResumeDisposition.REMOTE_OWNER;
        }
        if (task.status() != TaskStatus.QUEUED) {
            // 审批事务只会把批准或拒绝推进到 QUEUED。观察到其他中间态时不擅自改写，
            // 让现有 Lease Owner 或恢复协调器依据持久化状态继续裁决。
            return ApprovalResumeDisposition.DEFERRED;
        }

        AgentLogContext context = AgentLogContext.task(task.threadId(), task.turnId(), task.id());
        try {
            scheduler.submit(task.id());
            LOGGER.info(
                    "infinity.agent.approval.task_resumed",
                    context,
                    "attempt=" + task.attempt()
            );
            return ApprovalResumeDisposition.SCHEDULED;
        } catch (TaskLeaseUnavailableException remoteOwner) {
            LOGGER.info(
                    "infinity.agent.approval.resume_remote_owner",
                    context,
                    "attempt=" + task.attempt()
            );
            return ApprovalResumeDisposition.REMOTE_OWNER;
        } catch (RejectedExecutionException capacityUnavailable) {
            // 决定已经持久化，不能因本节点短时容量不足回滚用户选择。Task 保持 QUEUED，
            // RuntimeRecoveryMonitor 会在下一次扫描重新尝试认领。
            LOGGER.warn(
                    "infinity.agent.approval.resume_deferred",
                    context,
                    "reason=LOCAL_ADMISSION_UNAVAILABLE"
            );
            return ApprovalResumeDisposition.DEFERRED;
        } catch (IllegalStateException schedulerUnavailable) {
            // 调度器关闭或同一 Thread 正被本节点的其他恢复流程接管时，审批决定仍然有效。
            // 不在 HTTP 线程改写任务状态；保留 QUEUED 事实，交给有效控制面实例重新认领。
            LOGGER.warn(
                    "infinity.agent.approval.resume_deferred",
                    context,
                    "reason=" + schedulerUnavailable.getClass().getSimpleName()
            );
            return ApprovalResumeDisposition.DEFERRED;
        }
    }
}
