package dev.infinityagent.controlplane.history;

import dev.infinityagent.rollout.history.ThreadRollbackException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 把 Thread history 前置条件失败映射为不泄露内部状态的稳定 HTTP 冲突响应。
 *
 * <p>该 Advice 仅作用于 history 控制器，避免修改正在并行演进的全局异常处理器。</p>
 */
@RestControllerAdvice(assignableTypes = ThreadHistoryController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ThreadHistoryExceptionHandler {

    /**
     * 将活动 Turn、陈旧 head 或不可用 history 转换为稳定 409。
     *
     * @param exception 只携带稳定失败分类的历史异常
     * @return 不包含数据库、Rollout 正文或异常消息的响应
     */
    @ExceptionHandler(ThreadRollbackException.class)
    ResponseEntity<Map<String, Object>> handleRollbackFailure(
            ThreadRollbackException exception
    ) {
        String code = switch (exception.failure()) {
            case ACTIVE_TURN -> "THREAD_HISTORY_ACTIVE_TURN";
            case STALE_HEAD -> "THREAD_HISTORY_STALE_HEAD";
            case HISTORY_UNAVAILABLE -> "THREAD_HISTORY_UNAVAILABLE";
        };
        String message = switch (exception.failure()) {
            case ACTIVE_TURN -> "活动 Turn 结束前不能回滚历史";
            case STALE_HEAD -> "Thread history 已变化，请刷新 head 后重试";
            case HISTORY_UNAVAILABLE -> "Thread 尚无可回滚的 canonical history";
        };
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "code", code,
                "message", message,
                "reason", exception.failure().name()
        ));
    }
}
