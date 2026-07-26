package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.api.error.ModelNotRegisteredException;
import dev.infinityagent.controlplane.api.error.TaskNotFoundException;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.runtime.exception.UserInputRejectedException;
import dev.infinityagent.runtime.exception.AgentThreadNotFoundException;
import dev.infinityagent.runtime.exception.ActiveTurnExistsException;
import dev.infinityagent.runtime.exception.SteerTargetMismatchException;
import dev.infinityagent.workspace.path.WorkspaceAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

/**
 * 把控制面异常转换成稳定且不泄露内部信息的 HTTP 错误响应。
 */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(ApiExceptionHandler.class);

    /**
     * 将 Thread 不存在异常转换为标准的 404 响应。
     *
     * @param exception Thread 不存在异常
     * @return 不包含内部堆栈信息的错误载荷
     */
    @ExceptionHandler(AgentThreadNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, Object> handleThreadNotFound(AgentThreadNotFoundException exception) {
        return error("THREAD_NOT_FOUND", "Agent Thread 不存在");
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
        return error("TASK_NOT_FOUND", "Agent Task 不存在");
    }

    /**
     * 将不存在的 HTTP 路由转换为稳定 404，避免被通用异常收口为服务故障。
     *
     * @param exception Spring MVC 无匹配处理器异常
     * @return 固定路由不存在错误
     */
    @ExceptionHandler(NoHandlerFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, Object> handleRouteNotFound(NoHandlerFoundException exception) {
        return error("ROUTE_NOT_FOUND", "请求的接口不存在");
    }

    /**
     * 将统一输入命令拒绝转换为 Codex 风格稳定错误，并只返回字符统计。
     *
     * @param exception 不包含用户正文的输入拒绝异常
     * @return 包含错误码、最大字符数和实际字符数的安全载荷
     */
    @ExceptionHandler(UserInputRejectedException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, Object> handleUserInputRejected(UserInputRejectedException exception) {
        LOGGER.warn(
                "infinity.agent.api.input_rejected",
                AgentLogContext.empty(),
                "code=" + exception.errorCode()
                        + " actual_chars=" + exception.actualCharacters()
                        + " max_chars=" + exception.maximumCharacters()
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", exception.errorCode());
        payload.put("message", exception.getMessage());
        payload.put("max_chars", exception.maximumCharacters());
        payload.put("actual_chars", exception.actualCharacters());
        return Map.copyOf(payload);
    }

    /**
     * 将未登记的精确模型引用转换为稳定 400 响应。
     *
     * @param exception 精确模型目录拒绝异常
     * @return 不包含供应商异常正文的错误载荷
     */
    @ExceptionHandler(ModelNotRegisteredException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, Object> handleModelNotRegistered(ModelNotRegisteredException exception) {
        LOGGER.warn(
                "infinity.agent.api.model_rejected",
                AgentLogContext.empty(),
                "registered=false"
        );
        return error("MODEL_NOT_REGISTERED", "请求的模型未登记");
    }

    /**
     * 将工作区注册表和路径安全边界拒绝转换为稳定 400 响应。
     *
     * @param exception 工作区安全异常
     * @return 包含稳定失败分类且不暴露宿主机路径的错误载荷
     */
    @ExceptionHandler(WorkspaceAccessException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, Object> handleWorkspaceRejected(WorkspaceAccessException exception) {
        LOGGER.warn(
                "infinity.agent.api.workspace_rejected",
                AgentLogContext.empty(),
                "reason=" + exception.failure().name()
        );
        return Map.of(
                "code", "WORKSPACE_REJECTED",
                "message", "工作区选择不符合安全边界",
                "reason", exception.failure().name()
        );
    }

    /**
     * 将 Bean Validation、JSON 解析和普通参数错误转换为固定 400 响应。
     *
     * <p>异常消息可能包含字段值、解析位置或内部类型，因此不能直接回传。</p>
     *
     * @param exception 请求格式或普通参数异常
     * @return 固定且不泄露输入正文的错误载荷
     */
    @ExceptionHandler({
            IllegalArgumentException.class,
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class
    })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, Object> handleInvalidRequest(Exception exception) {
        LOGGER.warn(
                "infinity.agent.api.request_rejected",
                AgentLogContext.empty(),
                "reason=" + exception.getClass().getSimpleName()
        );
        return error("INVALID_REQUEST", "请求参数不合法");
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
        LOGGER.warn(
                "infinity.agent.api.capacity_exhausted",
                AgentLogContext.empty(),
                "capacityAvailable=false"
        );
        return error("AGENT_CAPACITY_EXHAUSTED", "Agent 当前容量已满，请稍后重试");
    }

    /**
     * 将新 Turn 与活动 Turn 冲突转换为显式 409，不自动改变为 Steer。
     *
     * @param exception 活动 Turn 冲突
     * @return 指引调用方改用显式 Steer 的安全错误
     */
    @ExceptionHandler(ActiveTurnExistsException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, Object> handleActiveTurnExists(ActiveTurnExistsException exception) {
        return Map.of(
                "code", "ACTIVE_TURN_EXISTS",
                "message", "Thread 已存在活动 Turn，请使用显式 Steer 接口",
                "active_turn_id", exception.activeTurnId()
        );
    }

    /**
     * 将 Steer expected Turn fencing 失败转换为稳定 409。
     *
     * @param exception Steer 目标变化异常
     * @return 不会把输入投递到其他 Turn 的冲突响应
     */
    @ExceptionHandler(SteerTargetMismatchException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, Object> handleSteerTargetMismatch(SteerTargetMismatchException exception) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", "STEER_TARGET_MISMATCH");
        payload.put("message", "预期 Turn 已不再活动，Steer 未被接纳");
        payload.put("expected_turn_id", exception.expectedTurnId());
        if (exception.actualTurnId() != null) {
            payload.put("actual_turn_id", exception.actualTurnId());
        }
        return Map.copyOf(payload);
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
        LOGGER.warn(
                "infinity.agent.api.thread_state_conflict",
                AgentLogContext.empty(),
                "conflict=true"
        );
        return error("THREAD_STATE_CONFLICT", "Agent Thread 当前状态不允许该操作");
    }

    /**
     * 将跨租户访问拒绝转换为不泄露对象存在性的 404。
     */
    @ExceptionHandler(SecurityException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, Object> handleTenantBoundary(SecurityException exception) {
        LOGGER.warn(
                "infinity.agent.api.tenant_boundary_rejected",
                AgentLogContext.empty(),
                "authorized=false"
        );
        return error("THREAD_NOT_FOUND", "Agent Thread 不存在");
    }

    /**
     * 将未分类异常收口为固定 500 响应，并只在日志中记录异常类型。
     *
     * @param exception 未分类异常
     * @return 不包含异常消息或堆栈的错误载荷
     */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    Map<String, Object> handleUnexpected(Exception exception) {
        LOGGER.error(
                "infinity.agent.api.unexpected_failure",
                AgentLogContext.empty(),
                exception
        );
        return error("INTERNAL_ERROR", "服务暂时无法处理该请求");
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
