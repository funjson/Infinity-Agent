package dev.infinityagent.model.request;

import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelInfo;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 封装一次 Provider 无关的模型采样请求。
 *
 * <p>可信基础指令与普通消息分层保存，协议适配器必须把前者映射到供应商提供的最高可信
 * 指令入口。该对象的安全摘要不会展开基础指令、消息正文或工具结构。</p>
 *
 * @param threadId Thread 标识
 * @param turnId Turn 标识
 * @param taskId Task 标识
 * @param stepId Step 标识
 * @param stepNumber Step 序号
 * @param taskAttempt 跨执行者写入隔离使用的 Task attempt
 * @param modelAttempt 同一 Step 内的供应商调用次数
 * @param snapshotFingerprint Step 上下文指纹
 * @param modelRef 供应商与模型标识
 * @param modelInfo Turn 冻结的模型协议和能力
 * @param baseInstructions Turn 冻结的可信基础指令正文
 * @param messages Provider 无关的有序消息历史
 * @param tools 本次采样可见的工具目录
 * @param maxOutputTokens 最大输出 Token 数
 */
public record ModelRequest(
        UUID threadId,
        UUID turnId,
        UUID taskId,
        UUID stepId,
        int stepNumber,
        int taskAttempt,
        int modelAttempt,
        String snapshotFingerprint,
        ModelRef modelRef,
        ModelInfo modelInfo,
        String baseInstructions,
        List<ModelMessage> messages,
        List<ModelToolDefinition> tools,
        int maxOutputTokens
) {
    /**
     * 校验模型请求的关联标识、步骤信息、快照指纹、消息、工具目录和输出预算。
     */
    public ModelRequest {
        Objects.requireNonNull(threadId, "threadId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(stepId, "stepId 不能为空");
        snapshotFingerprint = requireText(snapshotFingerprint, "snapshotFingerprint");
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
        if (!modelRef.equals(modelInfo.modelRef())) {
            throw new IllegalArgumentException("modelInfo 与 modelRef 必须指向同一模型");
        }
        baseInstructions = requireInstructions(baseInstructions);
        if (!baseInstructions.equals(modelInfo.baseInstructions())) {
            throw new IllegalArgumentException("baseInstructions 必须来自当前 Turn 冻结的 ModelInfo");
        }
        messages = List.copyOf(Objects.requireNonNull(messages, "messages 不能为空"));
        tools = List.copyOf(Objects.requireNonNull(tools, "tools 不能为空"));
        if (stepNumber < 1 || taskAttempt < 1 || modelAttempt < 1 || maxOutputTokens < 1) {
            throw new IllegalArgumentException(
                    "stepNumber、taskAttempt、modelAttempt 和 maxOutputTokens 必须为正数"
            );
        }
    }
    /**
     * 基于当前请求创建模型调用重试次数更新后的不可变副本。
     *
     * <p>Task attempt 是跨执行者写入隔离使用的 fencing token，模型重试不得修改它；
     * model attempt 只描述同一 Step 内的供应商调用次数。</p>
     *
     * @param nextModelAttempt 下一次模型调用尝试次数
     * @return 保留 Task attempt 和 Step 快照的新请求
     */
    public ModelRequest withModelAttempt(int nextModelAttempt) {
        return new ModelRequest(
                threadId, turnId, taskId, stepId, stepNumber, taskAttempt, nextModelAttempt,
                snapshotFingerprint,
                modelRef, modelInfo, baseInstructions, messages, tools, maxOutputTokens
        );
    }

    /**
     * 返回不包含可信指令、消息正文与工具结构的安全请求摘要。
     *
     * @return 只包含关联标识、次数、模型摘要和集合数量的安全文本
     */
    @Override
    public String toString() {
        return "ModelRequest[threadId=" + threadId
                + ", turnId=" + turnId
                + ", taskId=" + taskId
                + ", stepId=" + stepId
                + ", stepNumber=" + stepNumber
                + ", taskAttempt=" + taskAttempt
                + ", modelAttempt=" + modelAttempt
                + ", snapshotFingerprint=" + snapshotFingerprint
                + ", modelRef=" + modelRef
                + ", modelInfo=" + modelInfo
                + ", baseInstructions=***"
                + ", messageCount=" + messages.size()
                + ", toolCount=" + tools.size()
                + ", maxOutputTokens=" + maxOutputTokens + "]";
    }

    /**
     * 校验文本参数非空且去除首尾空白，校验失败时使用字段名称构造稳定异常。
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
     * 校验可信基础指令非空，并保留协议请求需要的原始文本。
     */
    private static String requireInstructions(String value) {
        Objects.requireNonNull(value, "baseInstructions 不能为空");
        if (value.isBlank()) {
            throw new IllegalArgumentException("baseInstructions 不能为空白");
        }
        return value;
    }
}
