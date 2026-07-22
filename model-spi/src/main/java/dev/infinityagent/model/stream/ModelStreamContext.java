package dev.infinityagent.model.stream;

import dev.infinityagent.model.request.ModelRequest;

import java.util.Objects;
import java.util.UUID;

/**
 * 标识一条模型流事件所属的 Thread、Turn、Task、Step 和模型尝试。
 *
 * <p>{@code modelAttempt} 是模型传输重试序号，不是 Task Attempt。客户端可用它区分
 * 首次流中已经展示的增量与后续重试增量，避免把两个模型尝试拼成一个响应。</p>
 *
 * @param threadId 会话标识
 * @param turnId 当前 Turn 标识
 * @param taskId 当前 Task 标识
 * @param stepId 当前 Step 标识
 * @param modelAttempt 当前模型传输尝试，从 1 开始
 */
public record ModelStreamContext(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        int modelAttempt
) {
    /**
     * 校验事件关联标识和模型尝试序号。
     */
    public ModelStreamContext {
        Objects.requireNonNull(threadId, "threadId must not be null");
        Objects.requireNonNull(turnId, "turnId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(stepId, "stepId must not be null");
        if (modelAttempt < 1) {
            throw new IllegalArgumentException("modelAttempt must be positive");
        }
    }

    /**
     * 从已经冻结模型尝试序号的请求创建流上下文。
     *
     * @param request 当前模型请求
     * @return 对应的流事件上下文
     */
    public static ModelStreamContext from(ModelRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        return new ModelStreamContext(
                request.threadId(),
                request.turnId(),
                request.taskId(),
                request.stepId(),
                request.modelAttempt()
        );
    }
}
