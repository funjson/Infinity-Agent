package dev.infinityagent.controlplane.history;

import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.rollout.history.ThreadHistoryService;
import dev.infinityagent.rollout.history.ThreadRollbackCommand;
import dev.infinityagent.rollout.history.ThreadRollbackException;
import dev.infinityagent.rollout.history.ThreadRollbackFailure;
import dev.infinityagent.rollout.history.ThreadRollbackResult;
import dev.infinityagent.rollout.store.RolloutStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * 提供 canonical Thread history head 查询和按用户轮次回滚接口。
 *
 * <p>回滚是同步的持久化操作：成功响应只会在 Rollout marker 与模型可见历史投影已经
 * 原子提交后返回。它不会撤销工作区修改、工具副作用或外部系统写入。</p>
 */
@RestController
@RequestMapping("/api/v1/threads/{threadId}/history")
public class ThreadHistoryController {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(
            ThreadHistoryController.class
    );
    private static final String USER_REQUEST_REASON = "USER_REQUEST";

    private final AgentFacade facade;
    private final RolloutStore rolloutStore;
    private final ThreadHistoryService historyService;
    private final Clock clock;

    /**
     * 创建 Thread history 控制器。
     *
     * @param facade Thread 存在性查询门面
     * @param rolloutStore canonical Rollout 查询端口
     * @param historyService 原子回滚应用服务
     * @param clock 回滚事实时间来源
     */
    public ThreadHistoryController(
            AgentFacade facade,
            RolloutStore rolloutStore,
            ThreadHistoryService historyService,
            Clock clock
    ) {
        this.facade = Objects.requireNonNull(facade, "facade 不能为空");
        this.rolloutStore = Objects.requireNonNull(rolloutStore, "rolloutStore 不能为空");
        this.historyService = Objects.requireNonNull(historyService, "historyService 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
    }

    /**
     * 查询客户端执行 optimistic fencing 所需的 canonical head。
     *
     * @param threadId Thread 标识
     * @return 当前已经提交的正数 Rollout head
     */
    @GetMapping("/head")
    public ThreadHistoryHeadResponse head(@PathVariable UUID threadId) {
        // 先使用统一 Thread 查询语义区分“不存在”和“存在但尚无 canonical 记录”。
        facade.getThread(threadId);
        try {
            long headSequence = rolloutStore.headSequence(threadId);
            if (headSequence <= 0) {
                logHistoryUnavailable(threadId);
                throw historyUnavailable();
            }
            return new ThreadHistoryHeadResponse(threadId, headSequence);
        } catch (IllegalArgumentException missingAfterRead) {
            // Store 仍是最终事实来源；若两次读取间 Thread 消失，转换为稳定历史错误。
            logHistoryUnavailable(threadId);
            throw historyUnavailable();
        }
    }

    /**
     * 按最新可见用户轮次数追加回滚标记。
     *
     * @param threadId Thread 标识
     * @param request 回滚数量、expected head 和幂等事件标识
     * @return 已提交 marker 与新历史修订
     */
    @PostMapping("/rollback")
    public ThreadRollbackResponse rollback(
            @PathVariable UUID threadId,
            @Valid @RequestBody ThreadRollbackRequest request
    ) {
        facade.getThread(threadId);
        ThreadRollbackCommand command = new ThreadRollbackCommand(
                threadId,
                request.numTurns(),
                request.expectedHeadSequence(),
                request.eventId(),
                USER_REQUEST_REASON,
                clock.instant()
        );
        try {
            ThreadRollbackResult result = historyService.rollback(command);
            LOGGER.info(
                    "infinity.agent.history.rollback_committed",
                    AgentLogContext.thread(threadId),
                    "numTurns=" + result.numTurns()
                            + " markerSequence=" + result.markerSequence()
                            + " historyRevision=" + result.historyRevision()
            );
            return ThreadRollbackResponse.from(result);
        } catch (ThreadRollbackException rejected) {
            LOGGER.warn(
                    "infinity.agent.history.rollback_rejected",
                    AgentLogContext.thread(threadId),
                    "failure=" + rejected.failure().name()
                            + " numTurns=" + request.numTurns()
            );
            throw rejected;
        }
    }

    /**
     * 描述客户端读取到的 canonical Rollout head。
     *
     * @param threadId Thread 标识
     * @param headSequence 当前正数 head
     */
    public record ThreadHistoryHeadResponse(UUID threadId, long headSequence) {
        /** 校验 Thread 标识和非负 head。 */
        public ThreadHistoryHeadResponse {
            Objects.requireNonNull(threadId, "threadId 不能为空");
            if (headSequence <= 0) {
                throw new IllegalArgumentException("headSequence 必须大于零");
            }
        }
    }

    /**
     * 描述一次带 optimistic head fencing 的用户历史回滚请求。
     *
     * @param numTurns 从可见历史尾部移除的用户轮次数
     * @param expectedHeadSequence 调用方最近读取的 canonical head
     * @param eventId 跨 HTTP 重试保持稳定的幂等事件标识
     */
    public record ThreadRollbackRequest(
            @Min(1) int numTurns,
            @Positive long expectedHeadSequence,
            @NotNull UUID eventId
    ) {
    }

    /**
     * 描述回滚事实和模型可见历史投影已经提交后的响应。
     *
     * @param markerSequence 新回滚标记的 canonical sequence
     * @param historyRevision 新模型可见历史修订号
     * @param numTurns 已移除的用户轮次数
     */
    public record ThreadRollbackResponse(
            long markerSequence,
            long historyRevision,
            int numTurns
    ) {
        /** 把纯历史服务结果转换为 HTTP 响应。 */
        static ThreadRollbackResponse from(ThreadRollbackResult result) {
            return new ThreadRollbackResponse(
                    result.markerSequence(),
                    result.historyRevision(),
                    result.numTurns()
            );
        }
    }

    /** 创建不携带数据库或物理存储细节的 history 不可用异常。 */
    private static ThreadRollbackException historyUnavailable() {
        return new ThreadRollbackException(
                ThreadRollbackFailure.HISTORY_UNAVAILABLE,
                "Thread history 不可用"
        );
    }

    /** 记录不包含物理存储或 Thread 正文的 history 不可用事件。 */
    private static void logHistoryUnavailable(UUID threadId) {
        LOGGER.warn(
                "infinity.agent.history.head_unavailable",
                AgentLogContext.thread(threadId),
                "canonicalHistory=false"
        );
    }
}
