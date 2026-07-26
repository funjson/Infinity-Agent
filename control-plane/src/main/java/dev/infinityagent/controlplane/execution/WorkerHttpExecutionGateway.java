package dev.infinityagent.controlplane.execution;

import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationRegistration;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.execution.ExecutionGateway;
import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.execution.model.ExecutionControl;
import dev.infinityagent.execution.model.ExecutionFailureKind;
import dev.infinityagent.execution.model.ExecutionReceipt;
import dev.infinityagent.execution.model.ExecutionRequest;
import dev.infinityagent.execution.model.ExecutionResult;
import dev.infinityagent.execution.model.ExecutionStatusSnapshot;
import dev.infinityagent.execution.patch.PatchExecutionRequest;
import dev.infinityagent.execution.process.ProcessExecutionRequest;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 通过内部 HTTP 协议调用独立 Worker 的执行网关。
 *
 * <p>该类型只负责传输，不执行命令、不解释补丁，也不做 Policy 决策。请求中的逻辑工作区
 * 与 Sandbox Profile 会由 Worker 再次校验。认证 Token 只写入请求头，不进入日志、异常消息
 * 或领域事件。</p>
 */
public final class WorkerHttpExecutionGateway implements ExecutionGateway {
    private static final String TOKEN_HEADER = "X-Infinity-Worker-Token";
    private static final InfinityLogger LOGGER = InfinityLogger.getLogger(WorkerHttpExecutionGateway.class);

    private final HttpClient httpClient;
    private final JsonMapper jsonMapper;
    private final URI baseUri;
    private final String authenticationToken;
    private final Duration requestTimeout;
    private final Duration pollInterval;
    private final int maximumResponseBytes;

    /**
     * 创建连接独立 Worker 的 HTTP 网关。
     *
     * @param httpClient JDK HTTP 客户端
     * @param jsonMapper Jackson 3 映射器
     * @param baseUri Worker 服务根地址
     * @param authenticationToken 内部认证 Token
     * @param requestTimeout 单次 HTTP 请求上限
     * @param pollInterval 等待执行终态的轮询间隔
     * @param maximumResponseBytes 单个 Worker 响应的内存上限
     */
    public WorkerHttpExecutionGateway(
            HttpClient httpClient,
            JsonMapper jsonMapper,
            URI baseUri,
            String authenticationToken,
            Duration requestTimeout,
            Duration pollInterval,
            long maximumResponseBytes
    ) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient 不能为空");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
        this.baseUri = normalizeBaseUri(baseUri);
        this.authenticationToken = requireText(authenticationToken, "authenticationToken");
        this.requestTimeout = requirePositive(requestTimeout, "requestTimeout");
        this.pollInterval = requirePositive(pollInterval, "pollInterval");
        if (maximumResponseBytes < 1024L || maximumResponseBytes > Integer.MAX_VALUE - 1L) {
            throw new IllegalArgumentException("maximumResponseBytes 超出支持范围");
        }
        this.maximumResponseBytes = (int) maximumResponseBytes;
    }

    /**
     * 按具体请求类型选择固定 Worker 端点并返回幂等派发回执。
     */
    @Override
    public ExecutionReceipt dispatch(ExecutionRequest request) {
        Objects.requireNonNull(request, "request 不能为空");
        String endpoint;
        if (request instanceof ProcessExecutionRequest) {
            endpoint = "/internal/v1/executions/process";
        } else if (request instanceof PatchExecutionRequest) {
            endpoint = "/internal/v1/executions/patch";
        } else {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.INVALID_REQUEST,
                    "UNSUPPORTED_EXECUTION_REQUEST",
                    "不支持的执行请求类型"
            );
        }

        ExecutionReceipt receipt = sendJson(
                "POST",
                endpoint,
                request,
                ExecutionReceipt.class,
                CancellationSignal.NONE,
                200,
                201,
                202
        );
        logDispatch(request, receipt);
        return receipt;
    }

    /**
     * 查询 Worker 对稳定 executionId 的当前认知。
     */
    @Override
    public ExecutionStatusSnapshot status(String executionId) {
        String safeId = requireExecutionId(executionId);
        return fetchStatus(safeId, CancellationSignal.NONE);
    }

    /**
     * 使用指定取消信号查询执行状态，供等待循环及时终止 HTTP I/O。
     */
    private ExecutionStatusSnapshot fetchStatus(
            String safeId,
            CancellationSignal cancellationSignal
    ) {
        return sendJson(
                "GET",
                "/internal/v1/executions/" + safeId,
                null,
                ExecutionStatusSnapshot.class,
                cancellationSignal,
                200
        );
    }

    /**
     * 轮询执行状态直至终态、等待预算耗尽或 Agent 取消。
     *
     * <p>等待超时只表示控制面本次观察窗口结束，不会把远端进程伪装成已停止。调用方可继续
     * 查询同一 executionId；真正的执行超时由 Worker 的请求预算收口。</p>
     */
    @Override
    public ExecutionResult await(
            String executionId,
            Duration waitTimeout,
            CancellationSignal cancellationSignal
    ) {
        String safeId = requireExecutionId(executionId);
        Duration timeout = requirePositive(waitTimeout, "waitTimeout");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        long deadline = System.nanoTime() + timeout.toNanos();

        while (true) {
            cancellationSignal.throwIfCancellationRequested();
            ExecutionStatusSnapshot snapshot = fetchStatus(safeId, cancellationSignal);
            if (snapshot.status().terminal()) {
                return sendJson(
                        "GET",
                        "/internal/v1/executions/" + safeId + "/result",
                        null,
                        ExecutionResult.class,
                        cancellationSignal,
                        200
                );
            }
            if (System.nanoTime() >= deadline) {
                throw new ExecutionGatewayException(
                        ExecutionFailureKind.TIMEOUT,
                        "WORKER_AWAIT_TIMEOUT",
                        "等待 Worker 终态超时"
                );
            }
            sleepUntilNextPoll(deadline, cancellationSignal);
        }
    }

    /**
     * 向 Worker 发送协作式中断或强制终止动作。
     */
    @Override
    public void control(String executionId, ExecutionControl control) {
        String safeId = requireExecutionId(executionId);
        Objects.requireNonNull(control, "control 不能为空");
        sendWithoutBody(
                "/internal/v1/executions/" + safeId + "/control",
                new ControlRequest(control),
                200,
                202,
                204
        );
    }

    /**
     * 发送 JSON 请求并把成功响应转换为领域对象。
     */
    private <T> T sendJson(
            String method,
            String path,
            Object requestBody,
            Class<T> responseType,
            CancellationSignal cancellationSignal,
            int... acceptedStatuses
    ) {
        WorkerResponse response = send(method, path, requestBody, cancellationSignal);
        requireAccepted(response, acceptedStatuses);
        try {
            return jsonMapper.readValue(response.body(), responseType);
        } catch (JacksonException protocolFailure) {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.TRANSPORT,
                    "WORKER_PROTOCOL_ERROR",
                    "Worker 返回了无法解析的协议响应",
                    protocolFailure
            );
        }
    }

    /**
     * 发送只关心 HTTP 状态的控制请求。
     */
    private void sendWithoutBody(String path, Object requestBody, int... acceptedStatuses) {
        WorkerResponse response = send(
                "POST",
                path,
                requestBody,
                CancellationSignal.NONE
        );
        requireAccepted(response, acceptedStatuses);
    }

    /**
     * 使用异步 HTTP 调用，使任务 Future 被中断时能够取消底层等待。
     */
    private WorkerResponse send(
            String method,
            String path,
            Object requestBody,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        cancellationSignal.throwIfCancellationRequested();
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve(path))
                .timeout(requestTimeout)
                .header("Accept", "application/json")
                .header(TOKEN_HEADER, authenticationToken);
        if (requestBody == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(writeJson(requestBody)));
        }

        var pending = httpClient.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        CancellationRegistration registration = cancellationSignal.onCancellation(
                () -> pending.cancel(true)
        );
        try {
            HttpResponse<InputStream> response = pending.get();
            return readBoundedResponse(response);
        } catch (InterruptedException interrupted) {
            // Future#get 可被 Harness 的强制中断唤醒；先取消 HTTP Future，避免连接继续占用资源。
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationRequestedException();
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof CancellationException) {
                throw new CancellationRequestedException();
            }
            ExecutionFailureKind failureKind = cause instanceof HttpTimeoutException
                    ? ExecutionFailureKind.TIMEOUT
                    : ExecutionFailureKind.TRANSPORT;
            throw new ExecutionGatewayException(
                    failureKind,
                    failureKind == ExecutionFailureKind.TIMEOUT
                            ? "WORKER_REQUEST_TIMEOUT"
                            : "WORKER_TRANSPORT_FAILURE",
                    "无法连接独立执行 Worker",
                    cause
            );
        } finally {
            // HTTP 等待结束后立即解除取消回调，避免长期 Task 在 CancellationSignal 中保留已完成 Future。
            registration.close();
        }
    }

    /**
     * 有界读取 Worker 响应，防止异常或被攻陷的内部服务耗尽控制面内存。
     */
    private WorkerResponse readBoundedResponse(HttpResponse<InputStream> response) {
        try (InputStream body = response.body()) {
            byte[] bytes = body.readNBytes(maximumResponseBytes + 1);
            if (bytes.length > maximumResponseBytes) {
                throw new ExecutionGatewayException(
                        ExecutionFailureKind.TRANSPORT,
                        "WORKER_RESPONSE_TOO_LARGE",
                        "Worker 响应超过控制面预算"
                );
            }
            return new WorkerResponse(
                    response.statusCode(),
                    new String(bytes, StandardCharsets.UTF_8)
            );
        } catch (IOException readFailure) {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.TRANSPORT,
                    "WORKER_RESPONSE_READ_FAILED",
                    "无法读取 Worker 响应",
                    readFailure
            );
        }
    }

    /**
     * 序列化 Worker 请求；序列化错误属于本地协议错误而不是可重试远端失败。
     */
    private String writeJson(Object requestBody) {
        try {
            return jsonMapper.writeValueAsString(requestBody);
        } catch (JacksonException invalidRequest) {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.INVALID_REQUEST,
                    "WORKER_REQUEST_SERIALIZATION_FAILED",
                    "无法序列化 Worker 请求",
                    invalidRequest
            );
        }
    }

    /**
     * 校验 HTTP 状态；错误响应仅解析稳定 code，不记录或传播 Worker 正文。
     */
    private void requireAccepted(WorkerResponse response, int... acceptedStatuses) {
        int statusCode = response.statusCode();
        for (int accepted : acceptedStatuses) {
            if (statusCode == accepted) {
                return;
            }
        }
        throw mapHttpFailure(statusCode, response.body());
    }

    /**
     * 把 Worker HTTP 状态映射为稳定执行失败分类。
     */
    private ExecutionGatewayException mapHttpFailure(int statusCode, String responseBody) {
        String workerCode = safeWorkerCode(responseBody);
        ExecutionFailureKind failureKind = switch (statusCode) {
            case 400 -> ExecutionFailureKind.INVALID_REQUEST;
            case 401, 403 -> ExecutionFailureKind.SANDBOX_DENIED;
            case 404 -> ExecutionFailureKind.UNKNOWN;
            case 408, 504 -> ExecutionFailureKind.TIMEOUT;
            case 409 -> ExecutionFailureKind.UNKNOWN;
            default -> ExecutionFailureKind.TRANSPORT;
        };
        return new ExecutionGatewayException(
                failureKind,
                workerCode,
                "Worker HTTP 请求失败，status=" + statusCode
        );
    }

    /**
     * 从错误 JSON 中提取受限机器码；不解析或传播可能包含正文的 message。
     */
    private String safeWorkerCode(String responseBody) {
        if (responseBody == null || responseBody.length() > 4096) {
            return "WORKER_HTTP_ERROR";
        }
        try {
            JsonNode root = jsonMapper.readTree(responseBody);
            JsonNode code = root == null ? null : root.get("code");
            if (code != null && code.isString()) {
                String value = code.stringValue();
                if (value != null && value.matches("[A-Z0-9_]{1,100}")) {
                    return value;
                }
            }
        } catch (JacksonException ignored) {
            // Worker 或代理返回非 JSON 时统一使用本地错误码，不能把响应正文带入异常。
        }
        return "WORKER_HTTP_ERROR";
    }

    /**
     * 在剩余等待预算内执行一次可中断的短轮询等待。
     */
    private void sleepUntilNextPoll(long deadline, CancellationSignal cancellationSignal) {
        long remainingNanos = Math.max(0L, deadline - System.nanoTime());
        long sleepNanos = Math.min(pollInterval.toNanos(), remainingNanos);
        if (sleepNanos <= 0L) {
            return;
        }
        try {
            TimeUnit.NANOSECONDS.sleep(sleepNanos);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationRequestedException();
        }
        cancellationSignal.throwIfCancellationRequested();
    }

    /**
     * 写入不含 Token、命令参数、补丁正文和 Worker 输出的派发日志。
     */
    private static void logDispatch(ExecutionRequest request, ExecutionReceipt receipt) {
        var identity = request.identity();
        AgentLogContext context = AgentLogContext.task(
                identity.threadId(),
                identity.turnId(),
                identity.taskId()
        ).withStep(identity.stepId()).withToolCall(identity.toolCallId());
        LOGGER.info(
                "infinity.agent.execution.worker.accepted",
                context,
                "executionId=" + receipt.executionId()
                        + " kind=" + request.kind()
                        + " status=" + receipt.status()
        );
    }

    /**
     * 合并 Worker 根地址与固定内部端点。
     */
    private URI resolve(String path) {
        return baseUri.resolve(path.startsWith("/") ? path.substring(1) : path);
    }

    /**
     * 规范化根地址并确保路径以斜杠结束，避免 URI.resolve 丢弃前缀。
     */
    private static URI normalizeBaseUri(URI value) {
        Objects.requireNonNull(value, "baseUri 不能为空");
        String text = value.toString();
        return URI.create(text.endsWith("/") ? text : text + "/");
    }

    /**
     * 校验 executionId 能安全进入 URI 路径且不会改变端点结构。
     */
    private static String requireExecutionId(String value) {
        String normalized = requireText(value, "executionId");
        if (!normalized.matches("[A-Za-z0-9._:-]{1,200}")) {
            throw new ExecutionGatewayException(
                    ExecutionFailureKind.INVALID_REQUEST,
                    "INVALID_EXECUTION_ID",
                    "executionId 格式非法"
            );
        }
        return normalized;
    }

    /**
     * 校验非空文本。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }

    /**
     * 校验正时长预算。
     */
    private static Duration requirePositive(Duration duration, String field) {
        Objects.requireNonNull(duration, field + " 不能为空");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(field + " 必须为正数");
        }
        return duration;
    }

    /**
     * 与 Worker 控制端点共享的最小 JSON 请求。
     */
    private record ControlRequest(ExecutionControl control) {
        /**
         * 校验控制动作存在。
         */
        private ControlRequest {
            Objects.requireNonNull(control, "control 不能为空");
        }
    }

    /**
     * 保存经过字节预算限制后的 Worker HTTP 响应。
     */
    private record WorkerResponse(int statusCode, String body) {
        /**
         * 校验状态码和响应正文存在。
         */
        private WorkerResponse {
            if (statusCode < 100 || statusCode > 599) {
                throw new IllegalArgumentException("HTTP 状态码非法");
            }
            body = body == null ? "" : body;
        }
    }
}
