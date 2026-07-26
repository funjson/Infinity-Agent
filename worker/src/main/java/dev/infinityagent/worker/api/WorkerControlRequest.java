package dev.infinityagent.worker.api;

import dev.infinityagent.execution.model.ExecutionControl;

import java.util.Objects;

/**
 * 封装 Worker 执行中断或强制终止请求。
 */
public record WorkerControlRequest(ExecutionControl control) {
    /** 校验控制动作存在。 */
    public WorkerControlRequest {
        Objects.requireNonNull(control, "control 不能为空");
    }
}
