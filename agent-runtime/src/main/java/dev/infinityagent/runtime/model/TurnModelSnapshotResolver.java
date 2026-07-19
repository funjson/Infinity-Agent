package dev.infinityagent.runtime.model;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftException;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftKind;

import java.util.Objects;

/**
 * 创建并解析 Task 级无凭证模型快照。
 *
 * <p>Codex 的 TurnContext 在 Turn 开始时冻结 ModelInfo 与 Model Provider。Infinity 的
 * Java/MySQL 跨进程部署无法持久化 Provider 客户端和凭证，因此保存基础指令及其余
 * 无凭证执行契约。恢复节点必须先证明自身目录与该契约兼容，再从持久化快照重建
 * ModelInfo。该处理属于 <strong>Infinity 工程适配</strong>。</p>
 */
public final class TurnModelSnapshotResolver {
    private final ModelInfoCatalog modelInfoCatalog;

    /**
     * 创建模型快照解析器。
     *
     * @param modelInfoCatalog 当前执行节点已经启用的模型目录
     */
    public TurnModelSnapshotResolver(ModelInfoCatalog modelInfoCatalog) {
        this.modelInfoCatalog = Objects.requireNonNull(
                modelInfoCatalog,
                "modelInfoCatalog 不能为空"
        );
    }

    /**
     * 在新 Turn 创建时解析一次 ModelInfo，并生成无凭证持久化快照。
     *
     * @param modelRef Thread 绑定的模型引用
     * @return 当前目录中完整、稳定的模型执行契约
     */
    public TaskModelSnapshot capture(ModelRef modelRef) {
        return modelInfoCatalog.require(Objects.requireNonNull(modelRef, "modelRef 不能为空"))
                .toTaskModelSnapshot();
    }

    /**
     * 校验当前节点兼容性，并从 Task 自身快照重建本次请求使用的 ModelInfo。
     *
     * <p>校验失败发生在模型网关调用之前。API Key 不属于快照，也不参与比较，因此
     * 凭证轮换不会让进行中的 Turn 漂移。</p>
     *
     * @param task 待执行或恢复的持久化任务
     * @return 从持久化快照重建的 ModelInfo
     * @throws ModelConfigurationDriftException 模型删除或任一执行契约字段变化时抛出
     */
    public ModelInfo resolve(AgentTask task) {
        Objects.requireNonNull(task, "task 不能为空");
        TaskModelSnapshot saved = task.modelSnapshot();
        if (saved.isLegacyUnavailable()) {
            throw drift(task, ModelConfigurationDriftKind.LEGACY_SNAPSHOT_UNAVAILABLE);
        }

        TaskModelSnapshot current;
        try {
            current = modelInfoCatalog.require(saved.modelRef()).toTaskModelSnapshot();
        } catch (ModelException unavailable) {
            // 目录查找失败不能退化成普通模型调用错误；该任务在当前节点上没有兼容路由。
            throw drift(task, ModelConfigurationDriftKind.MODEL_UNAVAILABLE);
        }

        if (!saved.protocolName().equals(current.protocolName())) {
            throw drift(task, ModelConfigurationDriftKind.PROTOCOL_CHANGED);
        }
        if (!sameCapabilities(saved, current)) {
            throw drift(task, ModelConfigurationDriftKind.CAPABILITIES_CHANGED);
        }
        if (!saved.baseInstructions().equals(current.baseInstructions())) {
            // 基础指令属于可信模型策略，而不是普通会话消息；改变后继续旧 Turn 会让
            // 同一任务在恢复前后遵守两套不同约束，因此必须在领取执行权前阻断。
            throw drift(task, ModelConfigurationDriftKind.BASE_INSTRUCTIONS_CHANGED);
        }
        if (!saved.protocolProfileFingerprint().equals(current.protocolProfileFingerprint())) {
            throw drift(task, ModelConfigurationDriftKind.PROTOCOL_PROFILE_CHANGED);
        }
        if (!saved.providerRouteFingerprint().equals(current.providerRouteFingerprint())) {
            throw drift(task, ModelConfigurationDriftKind.PROVIDER_ROUTE_CHANGED);
        }

        // 当前节点只证明自己能够执行；真正进入请求的仍是任务创建时冻结的快照。
        return ModelInfo.fromTaskModelSnapshot(saved);
    }

    /**
     * 比较四个会影响模型请求编译与 Tool Harness 行为的能力位。
     */
    private static boolean sameCapabilities(
            TaskModelSnapshot saved,
            TaskModelSnapshot current
    ) {
        return saved.functionTools() == current.functionTools()
                && saved.parallelToolCalls() == current.parallelToolCalls()
                && saved.strictToolSchema() == current.strictToolSchema()
                && saved.reasoningStateReplay() == current.reasoningStateReplay();
    }

    /**
     * 创建不包含供应商配置正文的稳定漂移异常。
     */
    private static ModelConfigurationDriftException drift(
            AgentTask task,
            ModelConfigurationDriftKind kind
    ) {
        return new ModelConfigurationDriftException(task.id(), kind);
    }
}
