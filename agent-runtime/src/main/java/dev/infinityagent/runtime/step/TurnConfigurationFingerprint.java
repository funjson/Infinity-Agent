package dev.infinityagent.runtime.step;

import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.runtime.support.Hashing;

import java.util.Objects;

/**
 * 计算影响 Agent Loop 语义的 Turn 配置指纹。
 *
 * <p>创建和恢复必须共用该算法。当前目录解析出的 ModelInfo 与任务持久化指纹不一致时，
 * Runtime 会在供应商调用前阻断，避免配置漂移改变线协议或模型能力。</p>
 */
public final class TurnConfigurationFingerprint {
    /**
     * 禁止实例化纯静态指纹工具。
     */
    private TurnConfigurationFingerprint() {
    }

    /**
     * 计算模型、工作区、预算和本地工具并行策略的稳定 SHA-256 指纹。
     *
     * @param modelInfo 模型静态信息
     * @param workspaceRef 工作区引用
     * @param maxSteps 最大 Step 数
     * @param maxOutputTokens 最大输出 Token
     * @param localParallelToolExecution 是否允许本地并行安全工具并发执行
     * @return 稳定配置指纹
     */
    public static String calculate(
            ModelInfo modelInfo,
            WorkspaceRef workspaceRef,
            int maxSteps,
            int maxOutputTokens,
            boolean localParallelToolExecution
    ) {
        Objects.requireNonNull(modelInfo, "modelInfo 不能为空");
        return calculate(
                modelInfo.toTaskModelSnapshot(),
                workspaceRef,
                maxSteps,
                maxOutputTokens,
                localParallelToolExecution
        );
    }

    /**
     * 使用持久化的无凭证模型快照计算 Turn 配置指纹。
     *
     * <p>恢复时不能用当前目录中的 ModelInfo 覆盖历史任务，因此指纹必须以 Task 自身
     * 保存的快照为输入；当前节点兼容性由模型快照解析器独立校验。</p>
     *
     * @param modelSnapshot 任务创建时冻结的模型执行契约
     * @param workspaceRef 工作区引用
     * @param maxSteps 最大 Step 数
     * @param maxOutputTokens 最大输出 Token
     * @param localParallelToolExecution 是否允许本地并行安全工具并发执行
     * @return 稳定配置指纹
     */
    public static String calculate(
            TaskModelSnapshot modelSnapshot,
            WorkspaceRef workspaceRef,
            int maxSteps,
            int maxOutputTokens,
            boolean localParallelToolExecution
    ) {
        Objects.requireNonNull(modelSnapshot, "modelSnapshot 不能为空");
        Objects.requireNonNull(workspaceRef, "workspaceRef 不能为空");
        return Hashing.sha256(String.join(
                "\n",
                modelSnapshot.fingerprintSource(),
                workspaceRef.workspaceId(),
                workspaceRef.workingDirectory(),
                Integer.toString(maxSteps),
                Integer.toString(maxOutputTokens),
                Boolean.toString(localParallelToolExecution)
        ));
    }
}
