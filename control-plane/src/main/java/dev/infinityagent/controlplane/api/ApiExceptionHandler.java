package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.api.error.TaskNotFoundException;
import dev.infinityagent.controlplane.api.error.ThreadNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

/**
 * 把控制面异常转换成稳定且不泄露内部信息的 HTTP 错误响应。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    /**
     * 将 Thread 不存在异常转换为标准的 404 响应。
     *
     * @param exception Thread 不存在异常
     * @return 不包含内部堆栈信息的错误载荷
     */
    @ExceptionHandler(ThreadNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, Object> handleThreadNotFound(ThreadNotFoundException exception) {
        return error("THREAD_NOT_FOUND", exception.getMessage());
    }

    /**
     * 将 Task 不存在异常转换为标准的 404 响应。
     *
     * @param exception Task 不存在异常
     * @return 不包含内部堆栈信息的错误载荷
     */
    @ExceptionHandler(TaskNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, Object> handleTaskNotFound(TaskNotFoundException exception) {
        return error("TASK_NOT_FOUND", exception.getMessage());
    }

    /**
     * 将参数校验和领域前置条件错误转换为 400 响应。
     *
     * @param exception 参数校验异常
     * @return 稳定的错误码和安全错误说明
     */
    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, Object> handleBadRequest(Exception exception) {
        return error("BAD_REQUEST", exception.getMessage());
    }

    /**
     * 将调度器容量耗尽转换为 429 响应，提示调用方稍后重试。
     *
     * @param exception 有界调度器拒绝异常
     * @return 容量耗尽错误载荷
     */
    @ExceptionHandler(RejectedExecutionException.class)
    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    Map<String, Object> handleBackpressure(RejectedExecutionException exception) {
        return error("AGENT_CAPACITY_EXHAUSTED", exception.getMessage());
    }

    /**
     * 将不允许的状态迁移或并发冲突转换为 409 响应。
     *
     * @param exception 状态冲突异常
     * @return 冲突错误载荷
     */
    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, Object> handleConflict(IllegalStateException exception) {
        return error("CONFLICT", exception.getMessage());
    }

    /**
     * 构造统一错误响应，并在异常消息为空时回退到稳定错误码。
     *
     * <p>该方法不返回异常类型、堆栈或请求正文，避免向客户端泄露实现细节。</p>
     *
     * @param code 稳定错误码
     * @param message 可安全返回的错误说明
     * @return 不可变错误载荷
     */
    private static Map<String, Object> error(String code, String message) {
        String safeMessage = message == null || message.isBlank() ? code : message;
        return Map.of("code", code, "message", safeMessage);
    }
}
