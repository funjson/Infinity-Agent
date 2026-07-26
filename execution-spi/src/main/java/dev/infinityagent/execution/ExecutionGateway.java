package dev.infinityagent.execution;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.execution.model.ExecutionControl;
import dev.infinityagent.execution.model.ExecutionReceipt;
import dev.infinityagent.execution.model.ExecutionRequest;
import dev.infinityagent.execution.model.ExecutionResult;
import dev.infinityagent.execution.model.ExecutionStatusSnapshot;

import java.time.Duration;

/**
 * 定义 Runtime 与独立不可信执行环境之间的唯一调用边界。
 *
 * <p>实现必须以 executionId 保证幂等。Runtime 在派发超时后应先调用
 * {@link #status(String)} 查询原执行，不能盲目再次产生副作用。</p>
 */
public interface ExecutionGateway {
    /**
     * 接受一个已经通过 Policy 和 Approval 的请求。
     *
     * @param request 受控执行请求
     * @return Worker 持久识别请求后的派发回执
     */
    ExecutionReceipt dispatch(ExecutionRequest request);

    /**
     * 查询 Worker 当前认知的执行状态。
     *
     * @param executionId 稳定执行标识
     * @return 状态快照
     */
    ExecutionStatusSnapshot status(String executionId);

    /**
     * 等待执行终态；等待超时不等于被执行进程超时。
     *
     * @param executionId 稳定执行标识
     * @param waitTimeout 本次等待上限
     * @param cancellationSignal Agent 取消信号
     * @return 确定执行结果
     */
    ExecutionResult await(
            String executionId,
            Duration waitTimeout,
            CancellationSignal cancellationSignal
    );

    /**
     * 向正在运行的沙箱发送中断或强制终止命令。
     *
     * @param executionId 稳定执行标识
     * @param control 控制动作
     */
    void control(String executionId, ExecutionControl control);
}
