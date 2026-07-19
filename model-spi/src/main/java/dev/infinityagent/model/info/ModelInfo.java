package dev.infinityagent.model.info;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.model.protocol.ModelProtocol;

import java.util.Objects;

/**
 * 保存一个具体模型的静态协议与能力快照。
 *
 * <p>该类型借鉴 Codex 的 {@code ModelInfo}：模型信息在 Turn 开始时冻结，后续 Step
 * 不能因为配置热更新而改变线上协议或工具能力。</p>
 *
 * @param modelRef 供应商与模型标识
 * @param protocol 模型使用的线协议
 * @param capabilities 模型能力
 * @param baseInstructions 该模型使用的可信基础指令正文
 * @param protocolProfileFingerprint 不含凭证的协议适配配置指纹
 * @param providerRouteFingerprint 不含凭证的供应商路由指纹
 */
public record ModelInfo(
        ModelRef modelRef,
        ModelProtocol protocol,
        ModelCapabilities capabilities,
        String baseInstructions,
        String protocolProfileFingerprint,
        String providerRouteFingerprint
) {
    /**
     * 校验模型引用、协议和能力对象完整。
     */
    public ModelInfo {
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        Objects.requireNonNull(protocol, "protocol 不能为空");
        Objects.requireNonNull(capabilities, "capabilities 不能为空");
        baseInstructions = requireInstructions(baseInstructions);
        protocolProfileFingerprint = requireText(
                protocolProfileFingerprint,
                "protocolProfileFingerprint"
        );
        providerRouteFingerprint = requireText(
                providerRouteFingerprint,
                "providerRouteFingerprint"
        );
    }

    /**
     * 返回用于 Turn 配置指纹的稳定文本，防止恢复时静默切换能力。
     *
     * @return 稳定能力描述
     */
    public String fingerprintSource() {
        return toTaskModelSnapshot().fingerprintSource();
    }

    /**
     * 把 Runtime 装配期模型信息冻结为可安全持久化的无凭证任务快照。
     *
     * @return 不包含 API Key、客户端或原始端点的任务模型快照
     */
    public TaskModelSnapshot toTaskModelSnapshot() {
        return new TaskModelSnapshot(
                modelRef,
                protocol.name(),
                baseInstructions,
                capabilities.functionTools(),
                capabilities.parallelToolCalls(),
                capabilities.strictToolSchema(),
                capabilities.reasoningStateReplay(),
                protocolProfileFingerprint,
                providerRouteFingerprint
        );
    }

    /**
     * 从已经持久化并通过当前节点兼容性校验的快照重建 ModelInfo。
     *
     * <p>调用方必须先确认当前 ModelInfo 与快照完全一致；该方法不会用当前目录值
     * 覆盖任务创建时的执行契约。</p>
     *
     * @param snapshot 已通过兼容性校验的任务模型快照
     * @return 供本次模型请求使用的冻结 ModelInfo
     */
    public static ModelInfo fromTaskModelSnapshot(TaskModelSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot 不能为空");
        return new ModelInfo(
                snapshot.modelRef(),
                ModelProtocol.valueOf(snapshot.protocolName()),
                new ModelCapabilities(
                        snapshot.functionTools(),
                        snapshot.parallelToolCalls(),
                        snapshot.strictToolSchema(),
                        snapshot.reasoningStateReplay()
                ),
                snapshot.baseInstructions(),
                snapshot.protocolProfileFingerprint(),
                snapshot.providerRouteFingerprint()
        );
    }

    /**
     * 返回不会暴露可信基础指令正文的安全模型摘要。
     *
     * @return 仅包含路由、能力与脱敏字段的摘要
     */
    @Override
    public String toString() {
        return "ModelInfo[modelRef=" + modelRef
                + ", protocol=" + protocol
                + ", capabilities=" + capabilities
                + ", baseInstructions=***"
                + ", protocolProfileFingerprint=" + protocolProfileFingerprint
                + ", providerRouteFingerprint=" + providerRouteFingerprint + "]";
    }

    /**
     * 校验指纹文本非空。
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
     * 校验可信基础指令非空，同时保持传给模型的原始正文不变。
     */
    private static String requireInstructions(String value) {
        Objects.requireNonNull(value, "baseInstructions 不能为空");
        if (value.isBlank()) {
            throw new IllegalArgumentException("baseInstructions 不能为空白");
        }
        return value;
    }
}
