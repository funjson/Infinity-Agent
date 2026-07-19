package dev.infinityagent.domain.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 保存一次 Agent Task 冻结使用的无凭证模型执行契约。
 *
 * <p>Codex 在 TurnContext 中同时冻结 ModelInfo 与 Model Provider。Infinity 为支持
 * Java 进程退出后的 MySQL 恢复，只持久化重建请求语义所需的模型标识、协议、可信
 * 基础指令、能力与路由指纹，不持久化 Provider 客户端、API Key 或其他凭证。该差异属于
 * <strong>Infinity 工程适配</strong>。</p>
 *
 * @param modelRef Provider 与模型标识
 * @param protocolName 线协议稳定名称
 * @param baseInstructions Task 创建时冻结的可信基础指令正文
 * @param functionTools 是否支持函数工具调用
 * @param parallelToolCalls 是否支持在线协议中声明并行工具调用
 * @param strictToolSchema 是否支持严格工具参数结构
 * @param reasoningStateReplay 是否支持回放供应商推理状态
 * @param protocolProfileFingerprint 不含凭证的协议适配配置指纹
 * @param providerRouteFingerprint 不含凭证的 Provider 路由指纹
 */
public record TaskModelSnapshot(
        ModelRef modelRef,
        String protocolName,
        String baseInstructions,
        boolean functionTools,
        boolean parallelToolCalls,
        boolean strictToolSchema,
        boolean reasoningStateReplay,
        String protocolProfileFingerprint,
        String providerRouteFingerprint
) {
    /** 已发布 Migration 无法反推旧任务模型契约时使用的稳定协议标记。 */
    public static final String LEGACY_UNAVAILABLE_PROTOCOL = "LEGACY_UNAVAILABLE";

    /**
     * 校验模型引用、协议名称和两个无凭证指纹完整。
     */
    public TaskModelSnapshot {
        Objects.requireNonNull(modelRef, "modelRef 不能为空");
        protocolName = requireText(protocolName, "protocolName");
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
     * 为 V8 之前无法反推完整模型执行契约的历史任务创建不可恢复标记。
     *
     * <p>旧任务只能被查询和审计；恢复路径会在供应商调用前稳定拒绝，不能根据当前
     * 配置猜测其原始协议或能力。</p>
     *
     * @param modelRef 历史任务保存的模型引用
     * @return 明确不可恢复的历史模型快照
     */
    public static TaskModelSnapshot legacyUnavailable(ModelRef modelRef) {
        return new TaskModelSnapshot(
                modelRef,
                LEGACY_UNAVAILABLE_PROTOCOL,
                "legacy-unavailable",
                false,
                false,
                false,
                false,
                "legacy-unavailable",
                "legacy-unavailable"
        );
    }

    /**
     * 判断该快照是否来自无法安全恢复的 V8 之前历史任务。
     *
     * @return 缺少原始模型执行契约时返回 {@code true}
     */
    public boolean isLegacyUnavailable() {
        return LEGACY_UNAVAILABLE_PROTOCOL.equals(protocolName);
    }

    /**
     * 返回不含凭证和基础指令正文的稳定执行契约文本，用于 Turn 配置指纹。
     *
     * <p>基础指令以 SHA-256 参与比较，既保持正文变化可见，也避免调用链中的临时
     * 指纹源字符串意外携带可信指令。</p>
     *
     * @return 按固定字段顺序拼接的执行契约
     */
    public String fingerprintSource() {
        return modelRef.providerId() + "\n" + modelRef.modelId() + "\n" + protocolName + "\n"
                + sha256(baseInstructions) + "\n"
                + functionTools + "\n"
                + parallelToolCalls + "\n"
                + strictToolSchema + "\n"
                + reasoningStateReplay + "\n"
                + protocolProfileFingerprint + "\n"
                + providerRouteFingerprint;
    }

    /**
     * 返回不会暴露可信基础指令正文的安全快照摘要。
     *
     * <p>Java record 的默认 {@code toString()} 会展开全部字段，因此该类型必须显式
     * 覆盖摘要；调用方仍不得把快照作为普通业务载荷写入日志。</p>
     *
     * @return 仅包含标识、能力与脱敏字段的摘要
     */
    @Override
    public String toString() {
        return "TaskModelSnapshot[modelRef=" + modelRef
                + ", protocolName=" + protocolName
                + ", baseInstructions=***"
                + ", functionTools=" + functionTools
                + ", parallelToolCalls=" + parallelToolCalls
                + ", strictToolSchema=" + strictToolSchema
                + ", reasoningStateReplay=" + reasoningStateReplay
                + ", protocolProfileFingerprint=" + protocolProfileFingerprint
                + ", providerRouteFingerprint=" + providerRouteFingerprint + "]";
    }

    /**
     * 校验文本字段非空并返回规范化值。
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
     * 校验可信基础指令必须包含非空白内容，同时保留原始换行与首尾空白。
     *
     * <p>基础指令会直接参与线协议请求，不能像标识符一样做 {@code trim} 后持久化，
     * 否则恢复后的请求正文会与 Task 创建时不同。</p>
     */
    private static String requireInstructions(String value) {
        Objects.requireNonNull(value, "baseInstructions 不能为空");
        if (value.isBlank()) {
            throw new IllegalArgumentException("baseInstructions 不能为空白");
        }
        return value;
    }

    /**
     * 计算可信基础指令的稳定摘要，避免指纹源字符串携带正文。
     *
     * @param value 待摘要的基础指令
     * @return 小写十六进制 SHA-256
     */
    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 是 Java 平台强制提供的算法；若运行时缺失，不能降级成不安全摘要。
            throw new IllegalStateException("运行环境不支持 SHA-256", impossible);
        }
    }
}
