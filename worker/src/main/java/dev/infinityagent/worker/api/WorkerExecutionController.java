package dev.infinityagent.worker.api;

import dev.infinityagent.execution.model.ExecutionReceipt;
import dev.infinityagent.execution.model.ExecutionStatusSnapshot;
import dev.infinityagent.execution.patch.PatchExecutionRequest;
import dev.infinityagent.execution.process.ProcessExecutionRequest;
import dev.infinityagent.worker.application.WorkerExecutionService;
import dev.infinityagent.worker.security.WorkerAuthenticationException;
import dev.infinityagent.worker.security.WorkerTokenVerifier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * 暴露仅供 Control Plane 调用的内部 Worker 执行协议。
 */
@RestController
@RequestMapping("/internal/v1/executions")
public final class WorkerExecutionController {
    private static final String TOKEN_HEADER = "X-Infinity-Worker-Token";

    private final WorkerExecutionService service;
    private final WorkerTokenVerifier tokenVerifier;

    /** 创建内部执行控制器。 */
    public WorkerExecutionController(
            WorkerExecutionService service,
            WorkerTokenVerifier tokenVerifier
    ) {
        this.service = Objects.requireNonNull(service, "service 不能为空");
        this.tokenVerifier = Objects.requireNonNull(tokenVerifier, "tokenVerifier 不能为空");
    }

    /** 派发结构化进程执行。 */
    @PostMapping("/process")
    public ExecutionReceipt dispatchProcess(
            @RequestHeader(name = TOKEN_HEADER, required = false) String token,
            @RequestBody ProcessExecutionRequest request
    ) {
        authenticate(token);
        return service.dispatch(request);
    }

    /** 派发已经解析的补丁执行。 */
    @PostMapping("/patch")
    public ExecutionReceipt dispatchPatch(
            @RequestHeader(name = TOKEN_HEADER, required = false) String token,
            @RequestBody PatchExecutionRequest request
    ) {
        authenticate(token);
        return service.dispatch(request);
    }

    /** 查询执行状态。 */
    @GetMapping("/{executionId}")
    public ExecutionStatusSnapshot status(
            @RequestHeader(name = TOKEN_HEADER, required = false) String token,
            @PathVariable String executionId
    ) {
        authenticate(token);
        return service.status(executionId);
    }

    /** 获取终态结果；仍在运行时返回 202 和状态快照。 */
    @GetMapping("/{executionId}/result")
    public ResponseEntity<?> result(
            @RequestHeader(name = TOKEN_HEADER, required = false) String token,
            @PathVariable String executionId
    ) {
        authenticate(token);
        ExecutionStatusSnapshot status = service.status(executionId);
        if (!status.status().terminal()) {
            return ResponseEntity.accepted().body(status);
        }
        return ResponseEntity.ok(service.result(executionId));
    }

    /** 发送协作式中断或强制终止。 */
    @PostMapping("/{executionId}/control")
    public ResponseEntity<Void> control(
            @RequestHeader(name = TOKEN_HEADER, required = false) String token,
            @PathVariable String executionId,
            @RequestBody WorkerControlRequest request
    ) {
        authenticate(token);
        service.control(executionId, request.control());
        return ResponseEntity.accepted().build();
    }

    /** 统一执行认证，防止新增端点漏掉 Token 校验。 */
    private void authenticate(String token) {
        if (!tokenVerifier.matches(token)) {
            throw new WorkerAuthenticationException();
        }
    }
}
