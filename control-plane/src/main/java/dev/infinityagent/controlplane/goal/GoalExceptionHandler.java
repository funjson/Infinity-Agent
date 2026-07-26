package dev.infinityagent.controlplane.goal;

import dev.infinityagent.goal.plan.PlanOperationException;
import dev.infinityagent.goal.service.GoalErrorCode;
import dev.infinityagent.goal.service.GoalOperationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 把 Goal/Plan 稳定领域错误映射为控制面 HTTP 响应。
 */
@RestControllerAdvice(assignableTypes = GoalController.class)
public final class GoalExceptionHandler {

    /** 将 Goal 不存在和 CAS 冲突映射为可恢复客户端错误。 */
    @ExceptionHandler(GoalOperationException.class)
    ResponseEntity<GoalErrorResponse> handleGoal(GoalOperationException exception) {
        HttpStatus status = exception.errorCode() == GoalErrorCode.GOAL_NOT_FOUND
                ? HttpStatus.NOT_FOUND
                : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(new GoalErrorResponse(
                exception.errorCode().name(),
                exception.getMessage()
        ));
    }

    /** 将 Plan CAS 和归属冲突映射为 HTTP 409。 */
    @ExceptionHandler(PlanOperationException.class)
    ResponseEntity<GoalErrorResponse> handlePlan(PlanOperationException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new GoalErrorResponse(
                exception.errorCode().name(),
                exception.getMessage()
        ));
    }

    /**
     * 表示不包含 Prompt 或工具载荷的 Goal API 错误。
     *
     * @param code 稳定错误码
     * @param message 中文用户说明
     */
    public record GoalErrorResponse(String code, String message) {
    }
}
