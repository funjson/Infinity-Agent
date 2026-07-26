package dev.infinityagent.rollout.policy;

import dev.infinityagent.rollout.model.RolloutAppendBatch;
import dev.infinityagent.rollout.model.RolloutRecordDraft;
import dev.infinityagent.rollout.model.RolloutRecordType;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;

/**
 * 定义哪些稳定事实可以进入 canonical Rollout，以及载荷预算和 envelope 版本。
 *
 * <p>策略只接收 {@link RolloutRecordType}，因此模型 delta 等瞬时信号没有持久化入口。
 * 基础设施适配器必须在同一数据库事务提交 Rollout 与状态投影，不能先发布再持久化。</p>
 *
 * @param supportedSchemaVersions 支持的 envelope 版本
 * @param allowedRecordTypes 允许持久化的记录类型
 * @param maximumPayloadBytes 单条稳定载荷的 UTF-8 上限
 */
public record RolloutPersistencePolicy(
        Set<Integer> supportedSchemaVersions,
        Set<RolloutRecordType> allowedRecordTypes,
        int maximumPayloadBytes
) {
    /**
     * 第一版单条 canonical 载荷上限。
     *
     * <p>Codex 本地 Rollout 依赖文件追加与后台写入；Infinity 使用 MySQL LONGTEXT 保存稳定
     * envelope，因此必须在进入数据库前设置明确预算，避免单条模型或工具正文无限放大事务。
     * 该一 MiB 上限是 <strong>Infinity 工程适配</strong>，不是 Codex 公开常量。</p>
     */
    public static final int VERSION_ONE_MAXIMUM_PAYLOAD_BYTES = 1_048_576;

    /** 校验策略至少支持一个版本和一种记录类型，并具有正数载荷预算。 */
    public RolloutPersistencePolicy {
        supportedSchemaVersions = Set.copyOf(Objects.requireNonNull(
                supportedSchemaVersions,
                "supportedSchemaVersions 不能为空"
        ));
        allowedRecordTypes = Set.copyOf(Objects.requireNonNull(
                allowedRecordTypes,
                "allowedRecordTypes 不能为空"
        ));
        if (supportedSchemaVersions.isEmpty() || supportedSchemaVersions.stream().anyMatch(v -> v <= 0)) {
            throw new IllegalArgumentException("必须配置至少一个正数 schemaVersion");
        }
        if (allowedRecordTypes.isEmpty()) {
            throw new IllegalArgumentException("必须允许至少一种 RolloutRecordType");
        }
        if (maximumPayloadBytes <= 0) {
            throw new IllegalArgumentException("maximumPayloadBytes 必须大于零");
        }
    }

    /** 创建支持第一版全部 canonical 记录且具有单条一 MiB 载荷预算的基线策略。 */
    public static RolloutPersistencePolicy strictVersionOne() {
        return new RolloutPersistencePolicy(
                Set.of(1),
                Set.of(RolloutRecordType.values()),
                VERSION_ONE_MAXIMUM_PAYLOAD_BYTES
        );
    }

    /** 校验记录类型、版本和稳定载荷大小均符合当前持久化策略。 */
    public void validate(RolloutRecordDraft draft) {
        Objects.requireNonNull(draft, "draft 不能为空");
        if (!supportedSchemaVersions.contains(draft.schemaVersion())) {
            throw new IllegalArgumentException("不支持的 Rollout schemaVersion: " + draft.schemaVersion());
        }
        if (!allowedRecordTypes.contains(draft.recordType())) {
            throw new IllegalArgumentException("当前策略不允许记录类型: " + draft.recordType());
        }
        int payloadBytes = draft.payload().canonicalForm().getBytes(StandardCharsets.UTF_8).length;
        if (payloadBytes > maximumPayloadBytes) {
            throw new IllegalArgumentException("Rollout 载荷超过持久化预算");
        }
    }

    /**
     * 校验一个批次中的每条草稿都满足 schema、类型和载荷预算。
     *
     * @param batch 待进入 canonical Rollout 的完整批次
     */
    public void validateBatch(RolloutAppendBatch batch) {
        Objects.requireNonNull(batch, "batch 不能为空");
        batch.records().forEach(this::validate);
    }

    /**
     * 校验普通 {@code RolloutStore.append} 入口。
     *
     * <p>回滚不仅追加 marker，还必须在同一事务更新 Transcript 可见性、客户端 Item 和
     * Outbox。因此普通追加即使持有一个结构合法的 marker，也必须失败关闭。</p>
     *
     * @param batch 普通追加批次
     */
    public void validateOrdinaryAppend(RolloutAppendBatch batch) {
        validateBatch(batch);
        if (batch.records().stream()
                .anyMatch(record -> record.recordType() == RolloutRecordType.ROLLBACK_MARKER)) {
            throw new IllegalArgumentException("ROLLBACK_MARKER 只能通过专用回滚事务追加");
        }
    }

    /**
     * 校验专用回滚入口只追加一条回滚标记。
     *
     * @param batch 回滚 Store 在同一事务中形成的 marker 批次
     */
    public void validateRollbackAppend(RolloutAppendBatch batch) {
        validateBatch(batch);
        if (batch.records().size() != 1
                || batch.records().getFirst().recordType() != RolloutRecordType.ROLLBACK_MARKER) {
            throw new IllegalArgumentException("专用回滚追加必须且只能包含一条 ROLLBACK_MARKER");
        }
    }
}
