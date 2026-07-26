package dev.infinityagent.worker.api;

import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.worker.security.WorkerAuthenticationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 把 Worker 异常转换成不泄露执行载荷的稳定 HTTP 错误。
 */
@RestControllerAdvice
public final class WorkerExceptionHandler {
    /** 返回固定 401 认证失败。 */
    @ExceptionHandler(WorkerAuthenticationException.class)
    public ResponseEntity<WorkerErrorResponse> authenticationFailure() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new WorkerErrorResponse("WORKER_UNAUTHORIZED", "Worker 内部接口认证失败"));
    }

    /** 根据执行失败分类选择 HTTP 状态。 */
    @ExceptionHandler(ExecutionGatewayException.class)
    public ResponseEntity<WorkerErrorResponse> gatewayFailure(ExecutionGatewayException failure) {
        HttpStatus status = switch (failure.failureKind()) {
            case INVALID_REQUEST, UNKNOWN_WORKSPACE, SANDBOX_DENIED -> HttpStatus.BAD_REQUEST;
            case TIMEOUT -> HttpStatus.REQUEST_TIMEOUT;
            case CANCELLED, PROCESS_EXIT -> HttpStatus.CONFLICT;
            case TRANSPORT, UNKNOWN -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).body(new WorkerErrorResponse(
                failure.failureCode(),
                "Worker 无法完成请求"
        ));
    }

    /** 非法请求返回固定 400，不回显模型正文。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<WorkerErrorResponse> invalidRequest() {
        return ResponseEntity.badRequest()
                .body(new WorkerErrorResponse("INVALID_WORKER_REQUEST", "Worker 请求格式非法"));
    }
}
